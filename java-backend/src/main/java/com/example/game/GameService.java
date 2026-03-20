package com.example.game;

import com.example.database.DatabaseClient;
import io.vertx.core.AsyncResult;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.jdbcclient.JDBCPool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.RowSet;
import io.vertx.sqlclient.Tuple;

import java.util.Iterator;
import java.util.Locale;

public class GameService {
    // load all relevant data for the current active question
    private static final String LOAD_ACTIVE_QUESTION_SQL = """
            SELECT gs.id AS session_id,
                   gs.round_length,
                   gsq.question_index,
                   q.id AS question_id,
                   q.question_text,
                   q.difficulty,
                   q.correct_option,
                   c.name AS category_name
            FROM game_session_questions gsq
            JOIN game_sessions gs ON gs.id = gsq.game_session_id
            JOIN questions q ON q.id = gsq.question_id
            JOIN categories c ON c.id = q.category_id
            WHERE gs.state IN ('COUNTDOWN', 'QUESTION', 'EVALUATION')
              AND gsq.question_index = ?
            ORDER BY gs.id DESC
            LIMIT 1
            """;

    // load the four answer options for one question, ordered by option letter
    private static final String LOAD_OPTIONS_SQL = """
            SELECT option_letter, option_text
            FROM question_options
            WHERE question_id = ?
            ORDER BY option_letter ASC
            """;

    // save the submitted answer and the evaluation result
    private static final String SAVE_ANSWER_SQL = """
            INSERT INTO game_answers (
                game_session_id, user_id, question_id, answered_option,
                response_time_ms, time_bucket, is_correct, points_awarded
            )
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE
                answered_option = VALUES(answered_option),
                response_time_ms = VALUES(response_time_ms),
                time_bucket = VALUES(time_bucket),
                is_correct = VALUES(is_correct),
                points_awarded = VALUES(points_awarded)
            """;

    // mark the session as ended after the last question was evaluated
    private static final String END_SESSION_SQL = """
            UPDATE game_sessions
            SET state = 'ENDED', ended_at = NOW()
            WHERE id = ?
            """;

    // mark the session as aborted when the host cancels the game before it finishes
    private static final String ABORT_SESSION_SQL = """
            UPDATE game_sessions
            SET state = 'ABORTED', ended_at = NOW()
            WHERE id = ?
            """;

    // remove old result rows for the same session
    private static final String DELETE_SESSION_RESULTS_SQL = """
            DELETE FROM game_session_results
            WHERE game_session_id = ?
            """;

    // Save one final result row for every player who joined the round.
    private static final String SAVE_SESSION_RESULTS_SQL = """
            INSERT INTO game_session_results (
                game_session_id, user_id, total_points, total_response_time_ms,
                correct_count, answered_count, computed_at
            )
            SELECT gsp.game_session_id,
                   gsp.user_id,
                   COALESCE(SUM(ga.points_awarded), 0) AS total_points,
                   COALESCE(SUM(ga.response_time_ms), 0) AS total_response_time_ms,
                   COALESCE(SUM(CASE WHEN ga.is_correct = 1 THEN 1 ELSE 0 END), 0) AS correct_count,
                   COUNT(ga.id) AS answered_count,
                   NOW()
            FROM game_session_players gsp
            LEFT JOIN game_answers ga
                ON ga.game_session_id = gsp.game_session_id
               AND ga.user_id = gsp.user_id
            WHERE gsp.game_session_id = ?
            GROUP BY gsp.game_session_id, gsp.user_id
            ON DUPLICATE KEY UPDATE
                total_points = VALUES(total_points),
                total_response_time_ms = VALUES(total_response_time_ms),
                correct_count = VALUES(correct_count),
                answered_count = VALUES(answered_count),
                computed_at = VALUES(computed_at)
            """;

    // Load the saved ranking of one round from game_session_results.
    private static final String LOAD_SESSION_RESULTS_SQL = """
            SELECT gsr.game_session_id,
                   gsr.user_id,
                   COALESCE(u.display_name, u.username) AS username,
                   gsr.total_points,
                   gsr.total_response_time_ms,
                   gsr.correct_count,
                   gsr.answered_count
            FROM game_session_results gsr
            JOIN users u ON u.id = gsr.user_id
            WHERE gsr.game_session_id = ?
            ORDER BY gsr.total_points DESC,
                     gsr.total_response_time_ms ASC,
                     username ASC
            """;

    private final JDBCPool jdbcPool;

    // Create the service and reuse the shared database pool.
    public GameService() {
        this.jdbcPool = DatabaseClient.getInstance();
    }

    // Load the first question of the current active game session.
    public void fetchCurrentQuestion(Handler<AsyncResult<JsonObject>> handler) {
        fetchQuestionByIndex(1, handler);
    }

    // Load one question from the newest active session.
    public void fetchQuestionByIndex(int questionIndex, Handler<AsyncResult<JsonObject>> handler) {
        jdbcPool.preparedQuery(LOAD_ACTIVE_QUESTION_SQL).execute(Tuple.of(questionIndex), questionAr -> {
            if (questionAr.failed()) {
                handler.handle(Future.failedFuture(questionAr.cause()));
                return;
            }

            Iterator<Row> iterator = questionAr.result().iterator();
            if (!iterator.hasNext()) {
                handler.handle(Future.failedFuture("Keine aktive Frage gefunden."));
                return;
            }

            Row row = iterator.next();
            Number sessionId = (Number) row.getValue("session_id");
            Number questionId = (Number) row.getValue("question_id");
            Number currentQuestionIndex = (Number) row.getValue("question_index");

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

    // Validate one submitted answer, calculate the score and save the result in the database.
    public void submitAnswer(Long userId, Long questionId, String selectedOption, Integer responseTimeMs,
                             Handler<AsyncResult<JsonObject>> handler) {
        // A result can only be saved when both the player and the question are known.
        if (userId == null) {
            handler.handle(Future.failedFuture("Spieler-ID fehlt."));
            return;
        }
        if (questionId == null) {
            handler.handle(Future.failedFuture("Frage-ID fehlt."));
            return;
        }

        // Null or negative times are normalized so the scoring logic always works
        // with a valid non-negative response time
        int safeResponseTime = Math.max(responseTimeMs == null ? 30000 : responseTimeMs, 0);
        // Only A, B, C or D are accepted as valid answer options.
        String normalizedOption = normalizeOption(selectedOption);

        // The backend reads the active question again so the correct answer
        // always comes from the database and not from the client.
        loadActiveQuestionById(questionId, questionRes -> {
            if (questionRes.failed()) {
                handler.handle(Future.failedFuture(questionRes.cause()));
                return;
            }

            Row row = questionRes.result();
            long sessionId = ((Number) row.getValue("session_id")).longValue();
            String difficulty = row.getString("difficulty");
            String correctOption = row.getString("correct_option");

            // An answer is only correct when:
            // - a valid option was selected
            // - the selected option matches the stored correct option
            // - the answer arrived before the 30 second limit
            boolean isCorrect = normalizedOption != null
                    && correctOption != null
                    && correctOption.equalsIgnoreCase(normalizedOption)
                    && safeResponseTime < 30000;

            // The time bucket is used for statistics and shows in which time range the answer was submitted
            String bucket = timeBucket(safeResponseTime);
            // Wrong answers and timeouts always give 0 points.
            // Correct answers use base points * time factor
            double points = isCorrect ? basePoints(difficulty) * timeFactor(safeResponseTime) : 0.0;

            // The values are written into game_answers
            Tuple values = Tuple.of(
                    sessionId,
                    userId,
                    questionId,
                    normalizedOption,
                    safeResponseTime,
                    bucket,
                    isCorrect ? 1 : 0,
                    points
            );

            // Save the answer and return the evaluation result in the response
            jdbcPool.preparedQuery(SAVE_ANSWER_SQL).execute(values, saveRes -> {
                if (saveRes.failed()) {
                    handler.handle(Future.failedFuture(saveRes.cause()));
                    return;
                }

                // The response contains the correct option and the points awarded for this answer
                handler.handle(Future.succeededFuture(GameModel.answerResult(
                        sessionId,
                        questionId,
                        normalizedOption,
                        correctOption,
                        isCorrect,
                        points,
                        safeResponseTime
                )));
            });
        });
    }

    // Mark the current game session as finished after the last question was evaluated.
    public void finishSession(Long sessionId, Handler<AsyncResult<JsonObject>> handler) {
        if (sessionId == null) {
            handler.handle(Future.failedFuture("Session-ID fehlt."));
            return;
        }

        // Old result rows for the same session are removed first.
        jdbcPool.preparedQuery(DELETE_SESSION_RESULTS_SQL).execute(Tuple.of(sessionId), deleted -> {
            if (deleted.failed()) {
                handler.handle(Future.failedFuture(deleted.cause()));
                return;
            }

            // insert new result rows for all players who joined the session, based on their answers
            jdbcPool.preparedQuery(SAVE_SESSION_RESULTS_SQL).execute(Tuple.of(sessionId), saved -> {
                if (saved.failed()) {
                    handler.handle(Future.failedFuture(saved.cause()));
                    return;
                }

                // end the session after the result is saved
                jdbcPool.preparedQuery(END_SESSION_SQL).execute(Tuple.of(sessionId), query -> {
                    if (query.failed()) {
                        handler.handle(Future.failedFuture(query.cause()));
                        return;
                    }

                    handler.handle(Future.succeededFuture(new JsonObject()
                            .put("message", "Spiel beendet.")
                            .put("state", "ENDED")
                            .put("sessionId", sessionId)));
                });
            });
        });
    }

    // Mark the current game session as aborted when the host cancels the game before it finishes.
    public void abortSession(Long sessionId, Handler<AsyncResult<JsonObject>> handler) {
        if (sessionId == null) {
            handler.handle(Future.failedFuture("Session-ID fehlt."));
            return;
        }

        jdbcPool.preparedQuery(ABORT_SESSION_SQL).execute(Tuple.of(sessionId), query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            handler.handle(Future.succeededFuture(new JsonObject()
                    .put("message", "Spiel abgebrochen.")
                    .put("state", "ABORTED")
                    .put("sessionId", sessionId)));
        });
    }

    // Load the full round ranking for one finished session.
    public void fetchSessionResults(Long sessionId, Handler<AsyncResult<JsonObject>> handler) {
        if (sessionId == null) {
            handler.handle(Future.failedFuture("Session-ID fehlt."));
            return;
        }

        jdbcPool.preparedQuery(LOAD_SESSION_RESULTS_SQL).execute(Tuple.of(sessionId), query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            JsonObject payload = toSessionResults(query.result(), sessionId);
            if (payload == null) {
                handler.handle(Future.failedFuture("Keine Rundenergebnisse gefunden."));
                return;
            }

            handler.handle(Future.succeededFuture(payload));
        });
    }

    // Load the active question row that belongs to the given question ID.
    private void loadActiveQuestionById(Long questionId, Handler<AsyncResult<Row>> handler) {
        jdbcPool.preparedQuery("""
                SELECT gs.id AS session_id,
                       q.id AS question_id,
                       q.difficulty,
                       q.correct_option
                FROM game_session_questions gsq
                JOIN game_sessions gs ON gs.id = gsq.game_session_id
                JOIN questions q ON q.id = gsq.question_id
                WHERE gs.state IN ('COUNTDOWN', 'QUESTION', 'EVALUATION')
                  AND q.id = ?
                ORDER BY gs.id DESC
                LIMIT 1
                """).execute(Tuple.of(questionId), query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            Iterator<Row> rows = query.result().iterator();
            if (!rows.hasNext()) {
                handler.handle(Future.failedFuture("Keine aktive Frage gefunden."));
                return;
            }

            handler.handle(Future.succeededFuture(rows.next()));
        });
    }

    // Load the four answer options for one question.
    private void loadQuestionOptions(Long questionId, Handler<AsyncResult<JsonArray>> handler) {
        jdbcPool.preparedQuery(LOAD_OPTIONS_SQL).execute(Tuple.of(questionId), ar -> {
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

    // Convert the selected option into a safe value like A, B, C or D.
    private String normalizeOption(String option) {
        if (option == null || option.isBlank()) return null;

        String normalized = option.trim().toUpperCase(Locale.ROOT);
        if (!normalized.matches("[ABCD]")) return null;

        return normalized;
    }

    // Return the base points for the question difficulty.
    private double basePoints(String difficulty) {
        if ("HARD".equalsIgnoreCase(difficulty)) return 3.0;
        if ("MEDIUM".equalsIgnoreCase(difficulty)) return 2.0;
        return 1.0;
    }

    // Map the response time to the matching scoring bucket code.
    private String timeBucket(int responseTimeMs) {
        if (responseTimeMs < 5000) return "T0_5";
        if (responseTimeMs < 10000) return "T5_10";
        if (responseTimeMs < 15000) return "T10_15";
        if (responseTimeMs < 20000) return "T15_20";
        if (responseTimeMs < 25000) return "T20_25";
        if (responseTimeMs < 30000) return "T25_30";
        return "T30P";
    }

    // Return the time factor for the given response time
    private double timeFactor(int responseTimeMs) {
        if (responseTimeMs < 5000) return 1.0;  // between 0 and 5 seconds
        if (responseTimeMs < 10000) return 0.9; // between 5 and 10 seconds
        if (responseTimeMs < 15000) return 0.8; // between 10 and 15 seconds
        if (responseTimeMs < 20000) return 0.7; // between 15 and 20 seconds
        if (responseTimeMs < 25000) return 0.6; // between 20 and 25 seconds
        if (responseTimeMs < 30000) return 0.5; // between 25 and 30 seconds
        return 0.0;
    }

    // Convert the round length enum from the database into the numeric question count.
    private int fromRoundLength(String roundLength) {
        if ("Q10".equalsIgnoreCase(roundLength)) return 10;
        if ("Q20".equalsIgnoreCase(roundLength)) return 20;
        return 5;
    }

    // Convert the result rows into the JSON format used by the result page.
    private JsonObject toSessionResults(RowSet<Row> rows, Long sessionId) {
        JsonArray results = new JsonArray();
        int rank = 1;

        for (Row row : rows) {
            Number pointsValue = (Number) row.getValue("total_points");
            Number responseTimeValue = (Number) row.getValue("total_response_time_ms");
            Number correctValue = (Number) row.getValue("correct_count");
            Number answeredValue = (Number) row.getValue("answered_count");

            results.add(new JsonObject()
                    .put("rank", rank++)
                    .put("userId", row.getLong("user_id"))
                    .put("username", row.getString("username"))
                    .put("points", pointsValue == null ? 0 : pointsValue.doubleValue())
                    .put("responseTimeMs", responseTimeValue == null ? 0 : responseTimeValue.longValue())
                    .put("correctCount", correctValue == null ? 0 : correctValue.intValue())
                    .put("answeredCount", answeredValue == null ? 0 : answeredValue.intValue()));
        }

        if (results.isEmpty()) {
            return null;
        }

        return GameModel.sessionResults(sessionId, results);
    }
}
