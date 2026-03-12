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

}
