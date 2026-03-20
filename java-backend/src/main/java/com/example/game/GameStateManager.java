package com.example.game;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import com.example.http.HttpResponseUtil;
import com.example.player.PlayerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.vertx.core.Vertx;
import io.vertx.core.eventbus.EventBus;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;

public class GameStateManager {

    private static final Logger logger = LoggerFactory.getLogger(GameStateManager.class);

    private final List<String> activePlayers = Collections.synchronizedList(new ArrayList<>());
    private final List<String> activeControllers = Collections.synchronizedList(new ArrayList<>());
    private final List<Integer> currentSequence = Collections.synchronizedList(new ArrayList<>());

    private static GameStateManager instance;
    private final Vertx vertx;
    private final EventBus eventBus;
    private final GameService gameService;
    private final PlayerService playerService;
    private int currentQuestionIndex = 1; // Start with the first question by default
    private long currentSessionId = 0L;
    private int totalQuestions = 0;
    private long countdownTimerId = -1; // Timer ID for the countdown, -1 means no countdown is running
    private int countdownSecondsLeft = 0; // Remaining seconds for the countdown
    private long preQuestionTimerId = -1; // Timer ID for the pre-question check, -1 means no pre-question check is running
    private long questionTimerId = -1; // Timer for the current live question
    private long evaluationTimerId = -1; // Timer for the short result phase between questions
    private long questionPhaseEndsAt = 0L; // Absolute end timestamp for the active question

    private GameStateManager(Vertx vertx) {
        this.vertx = vertx;
        this.eventBus = vertx.eventBus();
        this.gameService = new GameService();
        this.playerService = new PlayerService();
        registerEventBusConsumers();
    }

    public static synchronized GameStateManager getInstance(Vertx vertx) {
        if (instance == null) {
            instance = new GameStateManager(vertx);
        }
        return instance;
    }


    public void registerRoutes(Router router) {
        // Endpoint to fetch the current question for the question page
        router.get("/api/game/current-question").handler(this::handleCurrentQuestion);
        // Endpoint to fetch the saved round results
        router.get("/api/game/results").handler(this::handleResults);
        // Endpoint to validate and save one answer
        router.post("/api/game/answer").handler(this::handleAnswer);
        // Endpoint to finish the session after the last question
        router.post("/api/game/finish").handler(this::handleFinishGame);
        // Endpoint to move to the next question
        router.post("/api/game/next-question").handler(this::handleNextQuestion);
        // Endpoint to check whether all active players are ready
        router.get("/api/game/ready-check").handler(this::handleReadyCheck);
    }

    // Return the current question as JSON and keep the local sequence in sync.
    private void handleCurrentQuestion(RoutingContext ctx) {
        gameService.fetchCurrentQuestion(result -> {
            if (result.failed()) {
                String message = result.cause().getMessage();
                int statusCode = "Keine aktive Frage gefunden.".equals(message) ? 404 : 500;
                logger.error("Aktuelle Frage konnte nicht geladen werden.", result.cause());
                HttpResponseUtil.respondError(ctx, statusCode, message);
                return;
            }

            currentSequence.clear();
            currentSequence.add(result.result().getInteger("questionIndex", 1));
            currentQuestionIndex = result.result().getInteger("questionIndex", 1);
            currentSessionId = result.result().getLong("sessionId", 0L);
            totalQuestions = result.result().getInteger("totalQuestions", 0);
            HttpResponseUtil.respondJson(ctx, 200, result.result());
        });
    }

    // Move to the next question.
    private void handleNextQuestion(RoutingContext ctx) {
        int nextIndex = currentQuestionIndex + 1;

        // Load the next question
        gameService.fetchQuestionByIndex(nextIndex, result -> {
            if (result.failed()) {
                String message = result.cause().getMessage();
                int statusCode = "Keine aktive Frage gefunden.".equals(message) ? 404 : 500;
                logger.error("Naechste Frage konnte nicht geladen werden.", result.cause());
                HttpResponseUtil.respondError(ctx, statusCode, message);
                return;
            }

            JsonObject question = result.result();
            currentSequence.clear();
            currentSequence.add(question.getInteger("questionIndex", nextIndex));
            currentQuestionIndex = question.getInteger("questionIndex", nextIndex);
            currentSessionId = question.getLong("sessionId", 0L);
            totalQuestions = question.getInteger("totalQuestions", 0);
            HttpResponseUtil.respondJson(ctx, 200, question);
        });
    }

    // Check one answer and return the evaluation result for the current player.
    private void handleAnswer(RoutingContext ctx) {
        JsonObject body = ctx.body().asJsonObject();
        if (body == null) {
            HttpResponseUtil.respondError(ctx, 400, "Antwortdaten fehlen.");
            return;
        }

        Long userId = body.getLong("userId");
        Long questionId = body.getLong("questionId");
        String selectedOption = body.getString("selectedOption");
        Integer responseTimeMs = body.getInteger("responseTimeMs");

        gameService.submitAnswer(userId, questionId, selectedOption, responseTimeMs, result -> {
            if (result.failed()) {
                String message = result.cause().getMessage();
                int statusCode = "Keine aktive Frage gefunden.".equals(message) ? 404 : 400;
                logger.error("Antwort konnte nicht bewertet werden.", result.cause());
                HttpResponseUtil.respondError(ctx, statusCode, message);
                return;
            }

            HttpResponseUtil.respondJson(ctx, 200, result.result());
        });
    }

    // Finish the current game after the last evaluation screen.
    private void handleFinishGame(RoutingContext ctx) {
        JsonObject body = ctx.body().asJsonObject();
        if (body == null) {
            HttpResponseUtil.respondError(ctx, 400, "Spieldaten fehlen.");
            return;
        }

        Long sessionId = body.getLong("sessionId");
        gameService.finishSession(sessionId, result -> {
            if (result.failed()) {
                logger.error("Spiel konnte nicht beendet werden.", result.cause());
                HttpResponseUtil.respondError(ctx, 400, result.cause().getMessage());
                return;
            }

            currentSequence.clear();
            currentQuestionIndex = 1;
            currentSessionId = 0L;
            totalQuestions = 0;
            cancelQuestionPhase();
            cancelEvaluationPhase();
            eventBus.publish("mqtt.game.state", new JsonObject()
                    .put("state", "END")
                    .put("sessionId", result.result().getLong("sessionId", sessionId))
                    .put("questionIndex", currentQuestionIndex)
                    .put("totalQuestions", totalQuestions));
            eventBus.publish("mqtt.game.end", new JsonObject()
                    .put("sessionId", result.result().getLong("sessionId", sessionId))
                    .put("totalQuestions", totalQuestions));
            HttpResponseUtil.respondJson(ctx, 200, result.result());
        });
    }

    // Return the final ranking of one finished session.
    private void handleResults(RoutingContext ctx) {
        String sessionIdValue = ctx.request().getParam("sessionId");
        if (sessionIdValue == null || sessionIdValue.isBlank()) {
            HttpResponseUtil.respondError(ctx, 400, "Session-ID fehlt.");
            return;
        }

        Long sessionId;
        try {
            sessionId = Long.parseLong(sessionIdValue);
        } catch (NumberFormatException error) {
            HttpResponseUtil.respondError(ctx, 400, "Session-ID ist ungueltig.");
            return;
        }

        gameService.fetchSessionResults(sessionId, result -> {
            if (result.failed()) {
                String message = result.cause().getMessage();
                int statusCode = "Keine Rundenergebnisse gefunden.".equals(message) ? 404 : 500;
                logger.error("Rundenergebnisse konnten nicht geladen werden.", result.cause());
                HttpResponseUtil.respondError(ctx, statusCode, message);
                return;
            }

            HttpResponseUtil.respondJson(ctx, 200, result.result());
        });
    }

    // Return the current ready status of all active players.
    private void handleReadyCheck(RoutingContext ctx) {
        // Get the current active players to include the count in the response
        var activePlayers = playerService.getActiveLobbyPlayers();

        HttpResponseUtil.respondJson(ctx, 200, new JsonObject()
                .put("allActivePlayersReady", areAllActivePlayersReady())
                .put("activePlayerCount", activePlayers.size())
                .put("countdownRunning", countdownTimerId != -1));
    }

    // Returns true only when there is at least one active player
    // and every active player is ready.
    private boolean areAllActivePlayersReady() {
        // Get the current active players to check their ready status
        var activePlayers = playerService.getActiveLobbyPlayers();
        if (activePlayers.isEmpty()) return false; // No active players, so we cannot start the game

        // Check if every active player is ready
        for (var player : activePlayers) {
            if (!player.isReady()) return false;
        }

        return true;
    }

    // Listen to changes in the ready status of players and evaluate whether to start or cancel the countdown
    private void registerEventBusConsumers() {
        eventBus.consumer("game.ready.changed", msg -> evaluateReadyState());
        eventBus.consumer("game.session.started", msg -> handleSessionStarted(asJson(msg.body())));
    }

    // Start the MQTT-driven question flow when the lobby countdown has created the active DB session.
    private void handleSessionStarted(JsonObject body) {
        cancelCountdown();
        cancelPreQuestionCheck();
        cancelQuestionPhase();
        cancelEvaluationPhase();

        currentQuestionIndex = 1;
        if (body != null) {
            currentSessionId = body.getLong("sessionId", 0L);
        }

        publishQuestionState();
    }

    // Abort the active game by canceling all timers, resetting the state and aborting the session in the database if it exists.
    private void abortActiveGame() {
        long sessionId = currentSessionId;
        if (sessionId <= 0L && questionTimerId == -1 && evaluationTimerId == -1 && countdownTimerId == -1) {
            return;
        }

        cancelCountdown();
        cancelPreQuestionCheck();
        cancelQuestionPhase();
        cancelEvaluationPhase();

        currentSequence.clear();
        currentQuestionIndex = 1;
        currentSessionId = 0L;
        totalQuestions = 0;

        if (sessionId > 0L) {
            gameService.abortSession(sessionId, result -> {
                if (result.failed()) {
                    logger.error("Aktives Spiel konnte nicht abgebrochen werden.", result.cause());
                    return;
                }

                publishLobbyState();
            });
            return;
        }

        publishLobbyState();
    }

    // Start a countdown when all active players are ready.
    // Cancel it again when one active player is no longer ready.
    private void evaluateReadyState() {
        boolean gameIsActive = currentSessionId > 0L || countdownTimerId != -1 || questionTimerId != -1 || evaluationTimerId != -1;
        if (gameIsActive && playerService.getActiveLobbyPlayers().isEmpty()) {
            abortActiveGame();
            return;
        }

        // If the game is already active, we do not want to interrupt it by starting a new countdown.
        if (gameIsActive) return;

        // If there is no active game, we check whether all active players are ready to start a new game.
        if (areAllActivePlayersReady()) {
            startCountdownIfNeeded();
            return;
        }

        cancelCountdown();
        cancelPreQuestionCheck();
        cancelQuestionPhase();
        cancelEvaluationPhase();
        publishLobbyState();
    }

    // Start a countdown of 3 seconds and publish the remaining time every second.
    private void startCountdownIfNeeded() {
        // If there is already a countdown running, we do not start a new one.
        if (countdownTimerId != -1) return;


        countdownSecondsLeft = 3; // Start with 3 seconds for the players to get ready
        // Publish the initial countdown state and the first tick
        publishCountdownState();
        publishCountdownTick(countdownSecondsLeft);

        // Set up a timer to tick every second and publish the remaining time
        countdownTimerId = vertx.setPeriodic(1000, timerId -> {
            countdownSecondsLeft--;

            // If there are still seconds left, publish the tick and wait for the next one
            if (countdownSecondsLeft > 0) {
                publishCountdownTick(countdownSecondsLeft);
                return;
            }

            // Countdown has finished, so we can start the game and reset the timer
            vertx.cancelTimer(timerId);
            countdownTimerId = -1;
            startPreQuestionCheck();
        });
    }

    // Cancel the countdown and reset the timer and remaining seconds
    private void cancelCountdown() {
        if (countdownTimerId == -1) return;

        vertx.cancelTimer(countdownTimerId);
        countdownTimerId = -1;
        countdownSecondsLeft = 0;
    }

    // Cancel the pre-question check timer if it is still running
    private void cancelPreQuestionCheck() {
        if (preQuestionTimerId == -1) return;

        vertx.cancelTimer(preQuestionTimerId);
        preQuestionTimerId = -1; // Reset the pre-question timer
    }

    // Cancel the active question timer if a new state interrupts the current question.
    private void cancelQuestionPhase() {
        if (questionTimerId == -1) return;

        vertx.cancelTimer(questionTimerId);
        questionTimerId = -1;
        questionPhaseEndsAt = 0L;
    }

    // Cancel the evaluation timer that would otherwise auto-advance the round.
    private void cancelEvaluationPhase() {
        if (evaluationTimerId == -1) return;

        vertx.cancelTimer(evaluationTimerId);
        evaluationTimerId = -1;
    }

    // Send a short ping before the question starts and disconnect controllers
    // that do not answer within 3 seconds
    private void startPreQuestionCheck() {
        if (preQuestionTimerId != -1) return;

        Instant pingSentAt = Instant.now(); // Record the time when the ping was sent

        // Publish a ping to all controllers to check if they are still responsive before the question starts
        for (var controller : playerService.getAllControllers()) {
            if (!"CONNECTED".equals(controller.getStatus().name())) {
                continue;
            }

            eventBus.publish("mqtt.controller.ping", new JsonObject()
                    .put("controllerId", controller.getControllerId())
                    .put("requestId", UUID.randomUUID().toString())
                    .put("kind", "pre-question"));
        }

        // set up a timer to check for controllers that did not answer the pre-question ping and disconnect them
        preQuestionTimerId = vertx.setTimer(3000, timerId -> {
            preQuestionTimerId = -1;

            // Disconnect controllers that did not answer the pre-question ping and publish their status as disconnected
            for (var controller : playerService.disconnectControllersWithoutPongSince(pingSentAt)) {
                logger.warn("Controller disconnected during pre-question ping: {}", controller.getControllerId());
                eventBus.publish("game.ready.changed", new JsonObject()
                        .put("controllerId", controller.getControllerId())
                        .put("reason", "pre-question-timeout"));

                // Publish the player status with disconnected=true for any player bound to this controller
                playerService.getBindingByControllerId(controller.getControllerId()).ifPresent(binding ->
                        eventBus.publish("mqtt.player.status", new JsonObject()
                                .put("playerId", binding.getUserId())
                                .put("username", binding.getUsername())
                                .put("controllerId", binding.getControllerId())
                                .put("ready", binding.isReady())
                                .put("disconnected", true)
                                .put("score", 0.0)));
            }

            publishQuestionState();
        });
    }

    // Publish the lobby state with the current question index and total questions
    private void publishLobbyState() {
        eventBus.publish("mqtt.game.state", new JsonObject()
                .put("state", "LOBBY")
                .put("sessionId", 0)
                .put("questionIndex", 0)
                .put("totalQuestions", 0));
    }

    // Publish the countdown state with the current question index and total questions
    private void publishCountdownState() {
        eventBus.publish("mqtt.game.state", new JsonObject()
                .put("state", "COUNTDOWN")
                .put("sessionId", 0)
                .put("questionIndex", currentQuestionIndex)
                .put("totalQuestions", 0));
    }

    // Publish the remaining seconds of the countdown to update the UI for players
    private void publishCountdownTick(int secondsLeft) {
        eventBus.publish("mqtt.game.countdown", new JsonObject()
                .put("sessionId", 0)
                .put("secondsLeft", secondsLeft));
    }

    // Publish the question state with the current question index and total questions
    private void publishQuestionState() {
        // Fetch the question data for the current question index to include it in the MQTT message
        gameService.fetchQuestionByIndex(currentQuestionIndex, result -> {
            if (result.failed()) {
                logger.error("Frage konnte nicht per MQTT veroeffentlicht werden.", result.cause());
                return;
            }

            JsonObject question = result.result();
            currentSessionId = question.getLong("sessionId", 0L);
            totalQuestions = question.getInteger("totalQuestions", 0);
            startQuestionPhase();
            eventBus.publish("mqtt.game.state", new JsonObject()
                    .put("state", "QUESTION")
                    .put("sessionId", currentSessionId)
                    .put("questionIndex", question.getInteger("questionIndex", currentQuestionIndex))
                    .put("totalQuestions", totalQuestions));
            eventBus.publish("mqtt.game.question", toMqttQuestionPayload(question));
        });
    }

    // Run the 30-second question phase on the server so MQTT controllers do not depend on REST polling.
    private void startQuestionPhase() {
        // Cancel any existing timers to avoid multiple overlapping timers
        cancelQuestionPhase();
        // We also cancel the evaluation phase
        cancelEvaluationPhase();
        questionPhaseEndsAt = System.currentTimeMillis() + 30_000L;

        // Start a new timer for the question phase
        questionTimerId = vertx.setTimer(30_000L, timerId -> {
            questionTimerId = -1;
            questionPhaseEndsAt = 0L;
            publishEvaluationState();
        });
    }

    // Publish the evaluation state and after 3 seconds either advance or end the round.
    private void publishEvaluationState() {
        eventBus.publish("mqtt.game.state", new JsonObject()
                .put("state", "EVALUATION")
                .put("sessionId", currentSessionId)
                .put("questionIndex", currentQuestionIndex)
                .put("totalQuestions", totalQuestions));

        cancelEvaluationPhase();
        evaluationTimerId = vertx.setTimer(3_000L, timerId -> {
            evaluationTimerId = -1;

            if (currentQuestionIndex >= totalQuestions) {
                finishCurrentGame();
                return;
            }

            currentQuestionIndex++;
            publishQuestionState();
        });
    }

    // Finish the active session and publish the MQTT end events for all controllers.
    private void finishCurrentGame() {
        if (currentSessionId <= 0) {
            logger.warn("Cannot finish MQTT game without an active session id");
            return;
        }

        gameService.finishSession(currentSessionId, result -> {
            if (result.failed()) {
                logger.error("MQTT game could not be finished.", result.cause());
                return;
            }

            eventBus.publish("mqtt.game.state", new JsonObject()
                    .put("state", "END")
                    .put("sessionId", currentSessionId)
                    .put("questionIndex", currentQuestionIndex)
                    .put("totalQuestions", totalQuestions));
            eventBus.publish("mqtt.game.end", new JsonObject()
                    .put("sessionId", currentSessionId)
                    .put("totalQuestions", totalQuestions));

            currentSequence.clear();
            currentQuestionIndex = 1;
            currentSessionId = 0L;
            totalQuestions = 0;
        });
    }

    // convert the event bus message body to a JsonObject if possible
    private JsonObject asJson(Object body) {
        if (body instanceof JsonObject jsonObject) {
            return jsonObject;
        }
        if (body instanceof String stringBody) {
            try {
                return new JsonObject(stringBody);
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    // Attach the current server-side question deadline so late subscribers see the correct remaining time.
    public JsonObject toMqttQuestionPayload(JsonObject question) {
        long endsAt = questionPhaseEndsAt > 0L ? questionPhaseEndsAt : System.currentTimeMillis() + 30_000L;
        int remainingSeconds = (int) Math.max(0L, Math.ceil((endsAt - System.currentTimeMillis()) / 1000.0));

        return question.copy()
                .put("remainingSeconds", remainingSeconds)
                .put("questionEndsAt", endsAt);
    }

}
