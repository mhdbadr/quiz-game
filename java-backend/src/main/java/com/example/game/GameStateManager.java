package com.example.game;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.example.http.HttpResponseUtil;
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
    private final EventBus eventBus;
    private final GameService gameService;
    private int currentQuestionIndex = 1; // Start with the first question by default

    private GameStateManager(Vertx vertx) {
        this.eventBus = vertx.eventBus();
        this.gameService = new GameService();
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

}
