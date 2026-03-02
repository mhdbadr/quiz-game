package com.example.game;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

public class GameModel {
    // Utility class for building the current-question response payload.
    private GameModel() {
    }

    // Create the JSON response returned to the question page.
    public static JsonObject question(Long sessionId, int questionIndex, int totalQuestions, Long questionId,
                                      String questionText, String category, String difficulty, JsonArray answers) {
        return new JsonObject()
                .put("sessionId", sessionId)
                .put("questionIndex", questionIndex)
                .put("totalQuestions", totalQuestions)
                .put("questionId", questionId)
                .put("questionText", questionText)
                .put("category", category)
                .put("difficulty", difficulty)
                .put("answers", answers)
                .put("remainingSeconds", 30);
    }
}
