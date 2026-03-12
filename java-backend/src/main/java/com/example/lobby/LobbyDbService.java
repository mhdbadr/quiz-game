package com.example.lobby;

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

public class LobbyDbService {
    private final JDBCPool jdbcPool;

    public LobbyDbService() {
        this.jdbcPool = DatabaseClient.getInstance();
    }

    // Fetch all category names from the database
    public void fetchCategories(Handler<AsyncResult<JsonArray>> handler) {
        jdbcPool.query("SELECT name FROM categories ORDER BY id ASC").execute(req -> {
            if (req.failed()) {
                handler.handle(Future.failedFuture(req.cause()));
                return;
            }

            JsonArray categories = new JsonArray();
            for (Row row : req.result()) {
                categories.add(row.getString("name"));
            }
            handler.handle(Future.succeededFuture(categories));
        });
    }

    // Fetch the full lobby state including config and all players
    public void fetchLobbyState(Handler<AsyncResult<JsonObject>> handler) {
        findOrCreateLobbySession(sessionRes -> {
            if (sessionRes.failed()) {
                handler.handle(Future.failedFuture(sessionRes.cause()));
                return;
            }

            Long sessionId = sessionRes.result();
            loadSessionConfig(sessionId, configRes -> {
                if (configRes.failed()) {
                    handler.handle(Future.failedFuture(configRes.cause()));
                    return;
                }

                // Show every known user in the lobby list.
                String sql = """
                        SELECT u.id AS user_id,
                            COALESCE(u.display_name, u.username) AS username,
                            CASE
                                WHEN gsp.user_id IS NOT NULL
                                     AND (c.status IS NULL OR c.status <> 'OFFLINE')
                                THEN gsp.is_ready
                                ELSE 0
                            END AS is_ready,
                            c.controller_id AS controller_id,
                            CASE
                                WHEN c.status = 'OFFLINE' THEN 1
                                ELSE 0
                            END AS disconnected,
                            COALESCE(h.best_points, 0) AS score
                        FROM users u
                        LEFT JOIN game_session_players gsp
                            ON gsp.user_id = u.id
                           AND gsp.game_session_id = ?
                        LEFT JOIN controllers c ON c.id = gsp.controller_id
                        LEFT JOIN (
                            SELECT user_id, MAX(total_points) AS best_points
                            FROM highscores
                            GROUP BY user_id
                        ) h ON h.user_id = u.id
                        ORDER BY
                            CASE
                                WHEN gsp.user_id IS NOT NULL
                                     AND (c.status IS NULL OR c.status <> 'OFFLINE') THEN 0
                                ELSE 1
                            END,
                            username ASC
                        """;

                jdbcPool.preparedQuery(sql).execute(Tuple.of(sessionId), playersAr -> {
                    if (playersAr.failed()) {
                        handler.handle(Future.failedFuture(playersAr.cause()));
                        return;
                    }

                    JsonArray players = new JsonArray();
                    for (Row row : playersAr.result()) {
                        Object readyValue = row.getValue("is_ready");
                        boolean ready = readyValue instanceof Boolean
                                ? (Boolean) readyValue
                                : ((Number) readyValue).intValue() == 1;
                        // Treat any user with an OFFLINE controller as disconnected
                        Object disconnectedValue = row.getValue("disconnected");
                        boolean disconnected = disconnectedValue instanceof Boolean
                                ? (Boolean) disconnectedValue
                                : ((Number) disconnectedValue).intValue() == 1;

                        Number scoreValue = (Number) row.getValue("score");
                        players.add(new JsonObject()
                                .put("userId", row.getLong("user_id"))
                                .put("username", row.getString("username"))
                                .put("ready", ready)
                                .put("controllerId", row.getString("controller_id"))
                                .put("disconnected", disconnected)
                                .put("score", scoreValue == null ? 0 : scoreValue.doubleValue()));
                    }

                    handler.handle(Future.succeededFuture(new JsonObject()
                            .put("state", "LOBBY")
                            .put("config", configRes.result())
                            .put("players", players)));
                });
            });
        });
    }

    // Create the user if needed and add the player to the current lobby session
    public void joinPlayer(String username, Handler<AsyncResult<JsonObject>> handler) {
        findOrCreateUser(username.trim(), userRes -> {
            if (userRes.failed()) {
                handler.handle(Future.failedFuture(userRes.cause()));
                return;
            }

            findOrCreateLobbySession(sessionRes -> {
                if (sessionRes.failed()) {
                    handler.handle(Future.failedFuture(sessionRes.cause()));
                    return;
                }

                jdbcPool.preparedQuery("INSERT IGNORE INTO game_session_players (game_session_id, user_id, is_ready) VALUES (?, ?, 0)")
                        .execute(Tuple.of(sessionRes.result(), userRes.result()), insertRes -> {
                            if (insertRes.failed()) {
                                handler.handle(Future.failedFuture(insertRes.cause()));
                                return;
                            }

                            handler.handle(Future.succeededFuture(new JsonObject()
                                    .put("message", "Spieler in Lobby registriert.")
                                    .put("sessionId", sessionRes.result())
                                    .put("userId", userRes.result())));
                        });
            });
        });
    }

    // Toggle the ready state for a player identified by username or userId
    public void toggleReady(String username, Long userId, Handler<AsyncResult<JsonObject>> handler) {
        if (userId != null) {
            toggleReadyByUserId(userId, handler);
            return;
        }

        findUserId(username.trim(), userRes -> {
            if (userRes.failed()) {
                handler.handle(Future.failedFuture(userRes.cause()));
                return;
            }
            if (userRes.result() == null) {
                handler.handle(Future.failedFuture("Spieler nicht gefunden."));
                return;
            }

            toggleReadyByUserId(userRes.result(), handler);
        });
    }

    // Update the current lobby configuration in the database
    public void updateConfig(JsonObject config, Handler<AsyncResult<JsonObject>> handler) {
        findOrCreateLobbySession(sessionRes -> {
            if (sessionRes.failed()) {
                handler.handle(Future.failedFuture(sessionRes.cause()));
                return;
            }

            Long sessionId = sessionRes.result();
            String roundLength = toRoundLength(config.getInteger("questionCount"));
            JsonArray categories = config.getJsonArray("categories", new JsonArray());
            JsonArray difficulties = config.getJsonArray("difficulties", new JsonArray());

            boolean allowEasy = containsIgnoreCase(difficulties, "easy");
            boolean allowMedium = containsIgnoreCase(difficulties, "medium");
            boolean allowHard = containsIgnoreCase(difficulties, "hard");

            if (!allowEasy && !allowMedium && !allowHard) {
                handler.handle(Future.failedFuture("Mindestens eine Schwierigkeit muss aktiviert sein."));
                return;
            }

            String updateSql = """
                    UPDATE game_sessions
                    SET round_length = ?, allow_easy = ?, allow_medium = ?, allow_hard = ?
                    WHERE id = ?
                    """;

            jdbcPool.preparedQuery(updateSql)
                    .execute(Tuple.of(roundLength, allowEasy ? 1 : 0, allowMedium ? 1 : 0, allowHard ? 1 : 0, sessionId), updateRes -> {
                        if (updateRes.failed()) {
                            handler.handle(Future.failedFuture(updateRes.cause()));
                            return;
                        }

                        replaceSessionCategories(sessionId, categories, replaceRes -> {
                            if (replaceRes.failed()) {
                                handler.handle(Future.failedFuture(replaceRes.cause()));
                                return;
                            }

                            loadSessionConfig(sessionId, configRes -> {
                                if (configRes.failed()) {
                                    handler.handle(Future.failedFuture(configRes.cause()));
                                    return;
                                }

                                handler.handle(Future.succeededFuture(new JsonObject()
                                        .put("message", "Lobby-Konfiguration aktualisiert.")
                                        .put("config", configRes.result())));
                            });
                        });
                    });
        });
    }

    // Validate lobby state and mark the session as started
    public void startGame(Handler<AsyncResult<JsonObject>> handler) {
        findOrCreateLobbySession(sessionRes -> {
            if (sessionRes.failed()) {
                handler.handle(Future.failedFuture(sessionRes.cause()));
                return;
            }

            Long sessionId = sessionRes.result();
            countNotReadyPlayers(sessionId, notReadyRes -> {
                if (notReadyRes.failed()) {
                    handler.handle(Future.failedFuture(notReadyRes.cause()));
                    return;
                }
                if (notReadyRes.result() > 0) {
                    handler.handle(Future.failedFuture("Nicht alle Spieler sind ready."));
                    return;
                }

                hasEnoughQuestions(sessionId, questionsRes -> {
                    if (questionsRes.failed()) {
                        handler.handle(Future.failedFuture(questionsRes.cause()));
                        return;
                    }
                    if (!questionsRes.result()) {
                        handler.handle(Future.failedFuture("Zu wenig Fragen für die aktuelle Lobby-Konfiguration."));
                        return;
                    }

                    jdbcPool.preparedQuery("""
                            UPDATE game_sessions
                            SET state = 'COUNTDOWN', started_at = NOW()
                            WHERE id = ?
                            """).execute(Tuple.of(sessionId), startRes -> {
                        if (startRes.failed()) {
                            handler.handle(Future.failedFuture(startRes.cause()));
                            return;
                        }

                        handler.handle(Future.succeededFuture(new JsonObject()
                                .put("message", "Spiel gestartet.")
                                .put("state", "COUNTDOWN")
                                .put("sessionId", sessionId)));
                    });
                });
            });
        });
    }

    // Toggle the ready state for a concrete user ID
    private void toggleReadyByUserId(Long userId, Handler<AsyncResult<JsonObject>> handler) {
        findOrCreateLobbySession(sessionRes -> {
            if (sessionRes.failed()) {
                handler.handle(Future.failedFuture(sessionRes.cause()));
                return;
            }

            String sql = """
                    UPDATE game_session_players
                    SET is_ready = CASE WHEN is_ready = 1 THEN 0 ELSE 1 END
                    WHERE game_session_id = ? AND user_id = ?
                    """;

            jdbcPool.preparedQuery(sql).execute(Tuple.of(sessionRes.result(), userId), updateRes -> {
                if (updateRes.failed()) {
                    handler.handle(Future.failedFuture(updateRes.cause()));
                    return;
                }

                handler.handle(Future.succeededFuture(new JsonObject().put("message", "Ready-Status aktualisiert.")));
            });
        });
    }

    // Load the persisted config for the current lobby session
    private void loadSessionConfig(Long sessionId, Handler<AsyncResult<JsonObject>> handler) {
        jdbcPool.preparedQuery("""
                SELECT round_length, allow_easy, allow_medium, allow_hard
                FROM game_sessions
                WHERE id = ?
                LIMIT 1
                """).execute(Tuple.of(sessionId), sessionAr -> {
            if (sessionAr.failed()) {
                handler.handle(Future.failedFuture(sessionAr.cause()));
                return;
            }

            Iterator<Row> sessionIterator = sessionAr.result().iterator();
            if (!sessionIterator.hasNext()) {
                handler.handle(Future.failedFuture("Lobby-Session nicht gefunden."));
                return;
            }

            Row sessionRow = sessionIterator.next();
            JsonArray difficulties = new JsonArray();
            if (toBoolean(sessionRow.getValue("allow_easy"))) difficulties.add("easy");
            if (toBoolean(sessionRow.getValue("allow_medium"))) difficulties.add("medium");
            if (toBoolean(sessionRow.getValue("allow_hard"))) difficulties.add("hard");

            jdbcPool.preparedQuery("""
                    SELECT c.name
                    FROM game_session_categories gsc
                    JOIN categories c ON c.id = gsc.category_id
                    WHERE gsc.game_session_id = ?
                    ORDER BY c.id ASC
                    """).execute(Tuple.of(sessionId), categoriesAr -> {
                if (categoriesAr.failed()) {
                    handler.handle(Future.failedFuture(categoriesAr.cause()));
                    return;
                }

                JsonArray categories = new JsonArray();
                for (Row categoryRow : categoriesAr.result()) {
                    categories.add(categoryRow.getString("name"));
                }

                handler.handle(Future.succeededFuture(new JsonObject()
                        .put("questionCount", fromRoundLength(sessionRow.getString("round_length")))
                        .put("categories", categories)
                        .put("difficulties", difficulties)));
            });
        });
    }

    // Replace the selected categories for the current lobby session
    private void replaceSessionCategories(Long sessionId, JsonArray categoryNames, Handler<AsyncResult<Void>> handler) {
        jdbcPool.preparedQuery("DELETE FROM game_session_categories WHERE game_session_id = ?")
                .execute(Tuple.of(sessionId), deleteAr -> {
                    if (deleteAr.failed()) {
                        handler.handle(Future.failedFuture(deleteAr.cause()));
                        return;
                    }

                    if (categoryNames == null || categoryNames.isEmpty()) {
                        handler.handle(Future.succeededFuture());
                        return;
                    }

                    insertCategories(sessionId, categoryNames, 0, handler);
                });
    }

    // Insert selected categories one by one for the current session
    private void insertCategories(Long sessionId, JsonArray categoryNames, int index, Handler<AsyncResult<Void>> handler) {
        if (index >= categoryNames.size()) {
            handler.handle(Future.succeededFuture());
            return;
        }

        jdbcPool.preparedQuery("""
                INSERT IGNORE INTO game_session_categories (game_session_id, category_id)
                SELECT ?, id
                FROM categories
                WHERE name = ?
                """).execute(Tuple.of(sessionId, categoryNames.getString(index)), insertAr -> {
            if (insertAr.failed()) {
                handler.handle(Future.failedFuture(insertAr.cause()));
                return;
            }

            insertCategories(sessionId, categoryNames, index + 1, handler);
        });
    }

    // Count players that are currently not ready
    private void countNotReadyPlayers(Long sessionId, Handler<AsyncResult<Integer>> handler) {
        jdbcPool.preparedQuery("""
                SELECT COUNT(*) AS not_ready_count
                FROM users u
                LEFT JOIN game_session_players gsp
                    ON gsp.user_id = u.id
                   AND gsp.game_session_id = ?
                LEFT JOIN controllers c ON c.id = gsp.controller_id
                WHERE c.status IS NULL OR c.status <> 'OFFLINE'
                  AND (gsp.user_id IS NULL OR gsp.is_ready = 0)
                """).execute(Tuple.of(sessionId), countAr -> {
            if (countAr.failed()) {
                handler.handle(Future.failedFuture(countAr.cause()));
                return;
            }

            Row row = countAr.result().iterator().next();
            Number countValue = (Number) row.getValue("not_ready_count");
            handler.handle(Future.succeededFuture(countValue.intValue()));
        });
    }

    // Check whether the filtered question pool is large enough for the selected mode
    private void hasEnoughQuestions(Long sessionId, Handler<AsyncResult<Boolean>> handler) {
        jdbcPool.preparedQuery("""
                SELECT gs.round_length, COUNT(q.id) AS question_count
                FROM game_sessions gs
                LEFT JOIN game_session_categories gsc ON gsc.game_session_id = gs.id
                LEFT JOIN questions q ON q.category_id = gsc.category_id
                    AND q.is_active = 1
                    AND (
                        (gs.allow_easy = 1 AND q.difficulty = 'EASY') OR
                        (gs.allow_medium = 1 AND q.difficulty = 'MEDIUM') OR
                        (gs.allow_hard = 1 AND q.difficulty = 'HARD')
                    )
                WHERE gs.id = ?
                GROUP BY gs.id, gs.round_length
                """).execute(Tuple.of(sessionId), questionsAr -> {
            if (questionsAr.failed()) {
                handler.handle(Future.failedFuture(questionsAr.cause()));
                return;
            }

            Iterator<Row> iterator = questionsAr.result().iterator();
            if (!iterator.hasNext()) {
                handler.handle(Future.succeededFuture(false));
                return;
            }

            Row row = iterator.next();
            Number questionCount = (Number) row.getValue("question_count");
            int requiredCount = fromRoundLength(row.getString("round_length"));
            handler.handle(Future.succeededFuture(questionCount != null && questionCount.intValue() >= requiredCount));
        });
    }

    // Check whether a JsonArray contains a string ignoring case
    private boolean containsIgnoreCase(JsonArray values, String expected) {
        for (Object value : values) {
            if (expected.equalsIgnoreCase(String.valueOf(value))) {
                return true;
            }
        }
        return false;
    }

    // Convert DB tinyint/boolean values to Java boolean
    private boolean toBoolean(Object value) {
        if (value instanceof Boolean boolValue) return boolValue;
        if (value instanceof Number numberValue) return numberValue.intValue() == 1;
        return false;
    }

    // Convert a question count from the UI to the DB enum
    private String toRoundLength(Integer questionCount) {
        if (questionCount == null || questionCount == 5) return "Q5";
        if (questionCount == 10) return "Q10";
        if (questionCount == 20) return "Q20";
        return "Q5";
    }

    // Convert the DB enum back to a numeric question count
    private int fromRoundLength(String roundLength) {
        if ("Q10".equalsIgnoreCase(roundLength)) return 10;
        if ("Q20".equalsIgnoreCase(roundLength)) return 20;
        return 5;
    }

    // Find the user ID for a given username
    private void findUserId(String username, Handler<AsyncResult<Long>> handler) {
        jdbcPool.preparedQuery("SELECT id FROM users WHERE username = ? LIMIT 1")
                .execute(Tuple.of(username), ar -> {
                    if (ar.failed()) {
                        handler.handle(Future.failedFuture(ar.cause()));
                        return;
                    }

                    Iterator<Row> iterator = ar.result().iterator();
                    if (!iterator.hasNext()) {
                        handler.handle(Future.succeededFuture((Long) null));
                        return;
                    }

                    Number idValue = (Number) iterator.next().getValue("id");
                    handler.handle(Future.succeededFuture(idValue.longValue()));
                });
    }

    // Find an existing user or create a new one if not found
    private void findOrCreateUser(String username, Handler<AsyncResult<Long>> handler) {
        findUserId(username, userLookup -> {
            if (userLookup.failed()) {
                handler.handle(Future.failedFuture(userLookup.cause()));
                return;
            }

            if (userLookup.result() != null) {
                handler.handle(Future.succeededFuture(userLookup.result()));
                return;
            }

            jdbcPool.preparedQuery(
                            "INSERT INTO users (username, password_hash, display_name) VALUES (?, ?, ?)")
                    .execute(Tuple.of(username, "", username), insertAr -> {
                        if (insertAr.failed()) {
                            handler.handle(Future.failedFuture(insertAr.cause()));
                            return;
                        }

                        findUserId(username, handler);
                    });
        });
    }

    // Find an existing lobby session or create a new one if none exists
    private void findOrCreateLobbySession(Handler<AsyncResult<Long>> handler) {
        jdbcPool.query("""
                SELECT id
                FROM game_sessions
                WHERE state = 'LOBBY'
                ORDER BY id DESC
                LIMIT 1
                """).execute(selectAr -> {
            if (selectAr.failed()) {
                handler.handle(Future.failedFuture(selectAr.cause()));
                return;
            }

            Iterator<Row> iterator = selectAr.result().iterator();
            if (iterator.hasNext()) {
                Number idValue = (Number) iterator.next().getValue("id");
                handler.handle(Future.succeededFuture(idValue.longValue()));
                return;
            }

            jdbcPool.query("""
                    INSERT INTO game_sessions (round_length, state)
                    VALUES ('Q5', 'LOBBY')
                    """).execute(insertAr -> {
                if (insertAr.failed()) {
                    handler.handle(Future.failedFuture(insertAr.cause()));
                    return;
                }

                jdbcPool.query("""
                        SELECT id
                        FROM game_sessions
                        WHERE state = 'LOBBY'
                        ORDER BY id DESC
                        LIMIT 1
                        """).execute(refetchAr -> {
                    if (refetchAr.failed()) {
                        handler.handle(Future.failedFuture(refetchAr.cause()));
                        return;
                    }

                    Iterator<Row> refetchIterator = refetchAr.result().iterator();
                    if (!refetchIterator.hasNext()) {
                        handler.handle(Future.failedFuture("Lobby-Session konnte nicht erstellt werden."));
                        return;
                    }

                    Number idValue = (Number) refetchIterator.next().getValue("id");
                    handler.handle(Future.succeededFuture(idValue.longValue()));
                });
            });
        });
    }
}
