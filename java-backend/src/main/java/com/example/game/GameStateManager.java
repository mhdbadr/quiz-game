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
    private long countdownTimerId = -1; // Timer ID for the countdown, -1 means no countdown is running
    private int countdownSecondsLeft = 0; // Remaining seconds for the countdown
    private long preQuestionTimerId = -1; // Timer ID for the pre-question check, -1 means no pre-question check is running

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
    }

    // Start a countdown when all active players are ready.
    // Cancel it again when one active player is no longer ready.
    private void evaluateReadyState() {
        if (areAllActivePlayersReady()) {
            startCountdownIfNeeded();
            return;
        }

        cancelCountdown();
        cancelPreQuestionCheck();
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
            eventBus.publish("mqtt.game.state", new JsonObject()
                    .put("state", "QUESTION")
                    .put("sessionId", question.getLong("sessionId", 0L))
                    .put("questionIndex", question.getInteger("questionIndex", currentQuestionIndex))
                    .put("totalQuestions", question.getInteger("totalQuestions", 0)));
            eventBus.publish("mqtt.game.question", question);
        });
    }

}
