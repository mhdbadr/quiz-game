package com.example.game;

import com.example.database.DatabaseClient;
import io.vertx.core.AsyncResult;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.jdbcclient.JDBCPool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;

import java.util.Iterator;

public class GameService {
    // Shared JDBC pool used for all game-related reads.
    private final JDBCPool jdbcPool;

    public GameService() {
        this.jdbcPool = DatabaseClient.getInstance();
    }

    // Load the first question
    public void fetchCurrentQuestion(Handler<AsyncResult<JsonObject>> handler) {
        fetchQuestionByIndex(1, handler);
    }

    // Load a question by its index in the active session.
    public void fetchQuestionByIndex(int questionIndex, Handler<AsyncResult<JsonObject>> handler) {
        // Query to find the active question for the current session
        jdbcPool.preparedQuery("""
                SELECT gs.id AS session_id,
                       gs.round_length,
                       gsq.question_index,
                       q.id AS question_id,
                       q.question_text,
                       q.difficulty,
                       c.name AS category_name
                FROM game_session_questions gsq
                JOIN game_sessions gs ON gs.id = gsq.game_session_id
                JOIN questions q ON q.id = gsq.question_id
                JOIN categories c ON c.id = q.category_id
                WHERE gs.state IN ('COUNTDOWN', 'QUESTION', 'EVALUATION')
                  AND gsq.question_index = ?
                ORDER BY gs.id DESC
                LIMIT 1
                """).execute(Tuple.of(questionIndex), questionAr -> {
            // Handle any database errors that occur during the query
            if (questionAr.failed()) {
                handler.handle(Future.failedFuture(questionAr.cause()));
                return;
            }

            // If no active question is found, return a 404 with a clear message
            Iterator<Row> iterator = questionAr.result().iterator();
            if (!iterator.hasNext()) {
                handler.handle(Future.failedFuture("Keine aktive Frage gefunden."));
                return;
            }

            // Extract the question details from the first row of the result
            Row row = iterator.next();
            Number sessionId = (Number) row.getValue("session_id");
            Number questionId = (Number) row.getValue("question_id");
            Number currentQuestionIndex = (Number) row.getValue("question_index");

            // Load the answer options for the question and build the final response JSON.
            loadQuestionOptions(questionId.longValue(), optionsRes -> {
                if (optionsRes.failed()) {
                    handler.handle(Future.failedFuture(optionsRes.cause()));
                    return;
                }

                handler.handle(Future.succeededFuture(GameModel.question(
                        sessionId.longValue(),
                        currentQuestionIndex.intValue(),
                        fromRoundLength(row.getString("round_length")),
                        questionId.longValue(),
                        row.getString("question_text"),
                        row.getString("category_name"),
                        row.getString("difficulty"),
                        optionsRes.result()
                )));
            });
        });
    }

    // Load all answer options for the selected question.
    private void loadQuestionOptions(Long questionId, Handler<AsyncResult<JsonArray>> handler) {
        jdbcPool.preparedQuery("""
                SELECT option_letter, option_text
                FROM question_options
                WHERE question_id = ?
                ORDER BY option_letter ASC
                """).execute(Tuple.of(questionId), ar -> {
            if (ar.failed()) {
                handler.handle(Future.failedFuture(ar.cause()));
                return;
            }

            JsonArray answers = new JsonArray();
            for (Row row : ar.result()) {
                answers.add(new JsonObject()
                        .put("key", row.getString("option_letter"))
                        .put("text", row.getString("option_text")));
            }

            handler.handle(Future.succeededFuture(answers));
        });
    }

    // Convert the DB round enum to the numeric total expected by the frontend.
    private int fromRoundLength(String roundLength) {
        if ("Q10".equalsIgnoreCase(roundLength)) return 10;
        if ("Q20".equalsIgnoreCase(roundLength)) return 20;
        return 5;
    }
}
