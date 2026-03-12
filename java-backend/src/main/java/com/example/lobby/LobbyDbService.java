package com.example.lobby;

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

public class LobbyDbService {
    private static final String FIND_LOBBY_SQL = """
            SELECT id
            FROM game_sessions
            WHERE state = 'LOBBY'
            ORDER BY id DESC
            LIMIT 1
            """;

    private static final String CREATE_LOBBY_SQL = """
            INSERT INTO game_sessions (round_length, state)
            VALUES ('Q5', 'LOBBY')
            """;

    private static final String LOAD_CONFIG_SQL = """
            SELECT round_length, allow_easy, allow_medium, allow_hard
            FROM game_sessions
            WHERE id = ?
            LIMIT 1
            """;

    private static final String LOAD_CATEGORIES_SQL = """
            SELECT c.name
            FROM game_session_categories gsc
            JOIN categories c ON c.id = gsc.category_id
            WHERE gsc.game_session_id = ?
            ORDER BY c.id ASC
            """;

    // This query builds the full player list for the lobby screen.
    // Important:
    // - all users stay visible
    // - "ready" is only true for players inside the current lobby
    // - players with an OFFLINE controller are marked as disconnected
    // - the best highscore is shown as the score column
    private static final String LOAD_PLAYERS_SQL = """
            SELECT u.id AS user_id,
                   COALESCE(u.display_name, u.username) AS username,
                   CASE
                       WHEN gsp.user_id IS NOT NULL
                            AND (ctrl.status IS NULL OR ctrl.status <> 'OFFLINE')
                       THEN gsp.is_ready
                       ELSE 0
                   END AS is_ready,
                   ctrl.controller_id AS controller_id,
                   CASE
                       WHEN ctrl.status = 'OFFLINE' THEN 1
                       ELSE 0
                   END AS disconnected,
                   COALESCE(score.best_points, 0) AS score
            FROM users u
            LEFT JOIN game_session_players gsp
                ON gsp.user_id = u.id
               AND gsp.game_session_id = ?
            LEFT JOIN controllers ctrl ON ctrl.id = gsp.controller_id
            LEFT JOIN (
                SELECT user_id, MAX(total_points) AS best_points
                FROM highscores
                GROUP BY user_id
            ) score ON score.user_id = u.id
            ORDER BY
                CASE
                    WHEN gsp.user_id IS NOT NULL
                         AND (ctrl.status IS NULL OR ctrl.status <> 'OFFLINE') THEN 0
                    ELSE 1
                END,
                username ASC
            """;

    private static final String FIND_USER_SQL = """
            SELECT id
            FROM users
            WHERE username = ?
            LIMIT 1
            """;

    private static final String CREATE_USER_SQL = """
            INSERT INTO users (username, password_hash, display_name)
            VALUES (?, ?, ?)
            """;

    private static final String JOIN_LOBBY_SQL = """
            INSERT IGNORE INTO game_session_players (game_session_id, user_id, is_ready)
            VALUES (?, ?, 0)
            """;

    private static final String TOGGLE_READY_SQL = """
            UPDATE game_session_players
            SET is_ready = CASE WHEN is_ready = 1 THEN 0 ELSE 1 END
            WHERE game_session_id = ? AND user_id = ?
            """;

    private static final String SAVE_CONFIG_SQL = """
            UPDATE game_sessions
            SET round_length = ?, allow_easy = ?, allow_medium = ?, allow_hard = ?
            WHERE id = ?
            """;

    private static final String DELETE_CATEGORIES_SQL = """
            DELETE FROM game_session_categories
            WHERE game_session_id = ?
            """;

    private static final String ADD_CATEGORY_SQL = """
            INSERT IGNORE INTO game_session_categories (game_session_id, category_id)
            SELECT ?, id
            FROM categories
            WHERE name = ?
            """;

    // A player blocks the game start when:
    // - the player is not disconnected
    // - and the player is not ready yet
    private static final String NOT_READY_SQL = """
            SELECT COUNT(*) AS count_value
            FROM users u
            LEFT JOIN game_session_players gsp
                ON gsp.user_id = u.id
               AND gsp.game_session_id = ?
            LEFT JOIN controllers ctrl ON ctrl.id = gsp.controller_id
            WHERE (ctrl.status IS NULL OR ctrl.status <> 'OFFLINE')
              AND (gsp.user_id IS NULL OR gsp.is_ready = 0)
            """;

    // Counts how many questions match the current lobby config
    // Only questions from the selected categories are counted
    // The selected difficulty flags decide which difficulty values are allowed
    private static final String MATCHING_QUESTIONS_SQL = """
            SELECT gs.round_length, COUNT(q.id) AS count_value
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
            """;

    private static final String DELETE_SESSION_QUESTIONS_SQL = """
            DELETE FROM game_session_questions
            WHERE game_session_id = ?
            """;

    // When the game starts, the session gets a fixed random question set
    private static final String SAVE_SESSION_QUESTIONS_SQL = """
            INSERT INTO game_session_questions (game_session_id, question_index, question_id)
            SELECT ?, picked.question_index, picked.question_id
            FROM (
                SELECT q.id AS question_id,
                       ROW_NUMBER() OVER (ORDER BY RAND()) AS question_index
                FROM game_sessions gs
                JOIN game_session_categories gsc ON gsc.game_session_id = gs.id
                JOIN questions q ON q.category_id = gsc.category_id
                WHERE gs.id = ?
                  AND q.is_active = 1
                  AND (
                      (gs.allow_easy = 1 AND q.difficulty = 'EASY') OR
                      (gs.allow_medium = 1 AND q.difficulty = 'MEDIUM') OR
                      (gs.allow_hard = 1 AND q.difficulty = 'HARD')
                  )
                ORDER BY RAND()
                LIMIT ?
            ) picked
            """;

    private static final String START_GAME_SQL = """
            UPDATE game_sessions
            SET state = 'COUNTDOWN', started_at = NOW()
            WHERE id = ?
            """;

    private static final String ABORT_OLD_GAMES_SQL = """
            UPDATE game_sessions
            SET state = 'ABORTED', ended_at = NOW()
            WHERE id <> ?
              AND state IN ('COUNTDOWN', 'QUESTION', 'EVALUATION')
            """;

    private final JDBCPool db;

    public LobbyDbService() {
        this.db = DatabaseClient.getInstance();
    }

    // The frontend needs the category names in a stable order.
    public void fetchCategories(Handler<AsyncResult<JsonArray>> handler) {
        db.query("SELECT name FROM categories ORDER BY id ASC").execute(query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            JsonArray list = new JsonArray();
            for (Row row : query.result()) {
                list.add(row.getString("name"));
            }
            handler.handle(Future.succeededFuture(list));
        });
    }

    // return current lobby state, config and player list
    public void fetchLobbyState(Handler<AsyncResult<JsonObject>> handler) {
        getLobbyId(lobby -> {
            if (lobby.failed()) {
                handler.handle(Future.failedFuture(lobby.cause()));
                return;
            }

            Long lobbyId = lobby.result();
            loadConfig(lobbyId, config -> {
                if (config.failed()) {
                    handler.handle(Future.failedFuture(config.cause()));
                    return;
                }

                loadPlayers(lobbyId, players -> {
                    if (players.failed()) {
                        handler.handle(Future.failedFuture(players.cause()));
                        return;
                    }

                    handler.handle(Future.succeededFuture(new JsonObject()
                            .put("state", "LOBBY")
                            .put("config", config.result())
                            .put("players", players.result())));
                });
            });
        });
    }

    // Join a lobby with a username. A new user is created if the name is not taken yet
    public void joinPlayer(String username, Handler<AsyncResult<JsonObject>> handler) {
        getOrCreateUserId(username.trim(), user -> {
            if (user.failed()) {
                handler.handle(Future.failedFuture(user.cause()));
                return;
            }

            getLobbyId(lobby -> {
                if (lobby.failed()) {
                    handler.handle(Future.failedFuture(lobby.cause()));
                    return;
                }

                Long userId = user.result();
                Long lobbyId = lobby.result();
                db.preparedQuery(JOIN_LOBBY_SQL).execute(Tuple.of(lobbyId, userId), join -> {
                    if (join.failed()) {
                        handler.handle(Future.failedFuture(join.cause()));
                        return;
                    }

                    handler.handle(Future.succeededFuture(new JsonObject()
                            .put("message", "Spieler in Lobby registriert.")
                            .put("sessionId", lobbyId)
                            .put("userId", userId)));
                });
            });
        });
    }

    // Ready can be toggled by userId or username.
    public void toggleReady(String username, Long userId, Handler<AsyncResult<JsonObject>> handler) {
        if (userId != null) {
            toggleReadyById(userId, handler);
            return;
        }

        findUserId(username.trim(), user -> {
            if (user.failed()) {
                handler.handle(Future.failedFuture(user.cause()));
                return;
            }
            if (user.result() == null) {
                handler.handle(Future.failedFuture("Spieler nicht gefunden."));
                return;
            }

            toggleReadyById(user.result(), handler);
        });
    }

    // Save question count, difficulties and categories for the current lobby.
    public void updateConfig(JsonObject config, Handler<AsyncResult<JsonObject>> handler) {
        getLobbyId(lobby -> {
            if (lobby.failed()) {
                handler.handle(Future.failedFuture(lobby.cause()));
                return;
            }

            Long lobbyId = lobby.result();
            JsonArray categories = config.getJsonArray("categories", new JsonArray());
            JsonArray difficulties = config.getJsonArray("difficulties", new JsonArray());

            boolean easy = hasText(difficulties, "easy");
            boolean medium = hasText(difficulties, "medium");
            boolean hard = hasText(difficulties, "hard");

            if (!easy && !medium && !hard) {
                handler.handle(Future.failedFuture("Mindestens eine Schwierigkeit muss aktiviert sein."));
                return;
            }

            saveConfig(lobbyId, config.getInteger("questionCount"), easy, medium, hard, saved -> {
                if (saved.failed()) {
                    handler.handle(Future.failedFuture(saved.cause()));
                    return;
                }

                saveCategories(lobbyId, categories, categoriesSaved -> {
                    if (categoriesSaved.failed()) {
                        handler.handle(Future.failedFuture(categoriesSaved.cause()));
                        return;
                    }

                    loadConfig(lobbyId, configResult -> {
                        if (configResult.failed()) {
                            handler.handle(Future.failedFuture(configResult.cause()));
                            return;
                        }

                        handler.handle(Future.succeededFuture(new JsonObject()
                                .put("message", "Lobby-Konfiguration aktualisiert.")
                                .put("config", configResult.result())));
                    });
                });
            });
        });
    }

    // Start is only allowed when all non-disconnected players are ready
    // and enough matching questions exist for the selected config.
    public void startGame(Handler<AsyncResult<JsonObject>> handler) {
        getLobbyId(lobby -> {
            if (lobby.failed()) {
                handler.handle(Future.failedFuture(lobby.cause()));
                return;
            }

            Long lobbyId = lobby.result();
            ensureAllReady(lobbyId, ready -> {
                if (ready.failed()) {
                    handler.handle(Future.failedFuture(ready.cause()));
                    return;
                }

                ensureEnoughQuestions(lobbyId, questions -> {
                    if (questions.failed()) {
                        handler.handle(Future.failedFuture(questions.cause()));
                        return;
                    }

                    abortOldGames(lobbyId, aborted -> {
                        if (aborted.failed()) {
                            handler.handle(Future.failedFuture(aborted.cause()));
                            return;
                        }

                        saveSessionQuestions(lobbyId, saved -> {
                            if (saved.failed()) {
                                handler.handle(Future.failedFuture(saved.cause()));
                                return;
                            }

                            startSession(lobbyId, handler);
                        });
                    });
                });
            });
        });
    }

    // Every user stays visible in the lobby.
    // "ready" only counts for players in the current lobby with no offline controller.
    private void loadPlayers(Long lobbyId, Handler<AsyncResult<JsonArray>> handler) {
        db.preparedQuery(LOAD_PLAYERS_SQL).execute(Tuple.of(lobbyId), query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            JsonArray players = new JsonArray();
            for (Row row : query.result()) {
                players.add(mapPlayer(row));
            }
            handler.handle(Future.succeededFuture(players));
        });
    }

    private JsonObject mapPlayer(Row row) {
        Number score = (Number) row.getValue("score");

        // MySQL/MariaDB can return tinyint columns as Number instead of Boolean.
        // isTrue(...) keeps the JSON mapping stable for the frontend.
        return new JsonObject()
                .put("userId", row.getLong("user_id"))
                .put("username", row.getString("username"))
                .put("ready", isTrue(row.getValue("is_ready")))
                .put("controllerId", row.getString("controller_id"))
                .put("disconnected", isTrue(row.getValue("disconnected")))
                .put("score", score == null ? 0 : score.doubleValue());
    }

    // Question count and difficulty flags are stored in game_sessions.
    private void saveConfig(Long lobbyId, Integer questionCount, boolean easy, boolean medium, boolean hard,
                            Handler<AsyncResult<Void>> handler) {
        Tuple values = Tuple.of(toRoundLength(questionCount), easy ? 1 : 0, medium ? 1 : 0, hard ? 1 : 0, lobbyId);
        db.preparedQuery(SAVE_CONFIG_SQL).execute(values, query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }
            handler.handle(Future.succeededFuture());
        });
    }

    // Category links are replaced completely on every config save.
    private void saveCategories(Long lobbyId, JsonArray categories, Handler<AsyncResult<Void>> handler) {
        db.preparedQuery(DELETE_CATEGORIES_SQL).execute(Tuple.of(lobbyId), deleted -> {
            if (deleted.failed()) {
                handler.handle(Future.failedFuture(deleted.cause()));
                return;
            }
            if (categories == null || categories.isEmpty()) {
                handler.handle(Future.succeededFuture());
                return;
            }

            addCategory(lobbyId, categories, 0, handler);
        });
    }

    private void addCategory(Long lobbyId, JsonArray categories, int index, Handler<AsyncResult<Void>> handler) {
        if (index >= categories.size()) {
            handler.handle(Future.succeededFuture());
            return;
        }

        // Categories are inserted one by one because the frontend sends names,
        // but the link table needs the matching category id from the database.
        db.preparedQuery(ADD_CATEGORY_SQL).execute(Tuple.of(lobbyId, categories.getString(index)), query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            addCategory(lobbyId, categories, index + 1, handler);
        });
    }

    // The game may start only if all players that are not disconnected are ready.
    private void ensureAllReady(Long lobbyId, Handler<AsyncResult<Void>> handler) {
        countNotReady(lobbyId, count -> {
            if (count.failed()) {
                handler.handle(Future.failedFuture(count.cause()));
                return;
            }
            if (count.result() > 0) {
                handler.handle(Future.failedFuture("Nicht alle Spieler sind ready."));
                return;
            }

            handler.handle(Future.succeededFuture());
        });
    }

    private void countNotReady(Long lobbyId, Handler<AsyncResult<Integer>> handler) {
        db.preparedQuery(NOT_READY_SQL).execute(Tuple.of(lobbyId), query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            handler.handle(Future.succeededFuture(readInt(query.result(), "count_value")));
        });
    }

    // The selected categories and difficulties must provide enough questions
    // for the chosen game mode.
    private void ensureEnoughQuestions(Long lobbyId, Handler<AsyncResult<Void>> handler) {
        db.preparedQuery(MATCHING_QUESTIONS_SQL).execute(Tuple.of(lobbyId), query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            Iterator<Row> rows = query.result().iterator();
            if (!rows.hasNext()) {
                handler.handle(Future.failedFuture("Zu wenig Fragen fuer die aktuelle Lobby-Konfiguration."));
                return;
            }

            Row row = rows.next();
            int available = readInt(row, "count_value");
            int required = fromRoundLength(row.getString("round_length"));

            // The selected game mode defines the exact number of questions
            // that must exist before the game is allowed to start.
            if (available < required) {
                handler.handle(Future.failedFuture("Zu wenig Fragen fuer die aktuelle Lobby-Konfiguration."));
                return;
            }

            handler.handle(Future.succeededFuture());
        });
    }

    // The session gets a fixed random question set when the game starts.
    private void saveSessionQuestions(Long lobbyId, Handler<AsyncResult<Void>> handler) {
        db.preparedQuery(LOAD_CONFIG_SQL).execute(Tuple.of(lobbyId), config -> {
            if (config.failed()) {
                handler.handle(Future.failedFuture(config.cause()));
                return;
            }

            Iterator<Row> rows = config.result().iterator();
            if (!rows.hasNext()) {
                handler.handle(Future.failedFuture("Lobby-Session nicht gefunden."));
                return;
            }

            int questionCount = fromRoundLength(rows.next().getString("round_length"));

            // Old session questions are removed first so the new game always uses
            // exactly the questions that belong to the current config.
            db.preparedQuery(DELETE_SESSION_QUESTIONS_SQL).execute(Tuple.of(lobbyId), deleted -> {
                if (deleted.failed()) {
                    handler.handle(Future.failedFuture(deleted.cause()));
                    return;
                }

                db.preparedQuery(SAVE_SESSION_QUESTIONS_SQL)
                        .execute(Tuple.of(lobbyId, lobbyId, questionCount), saved -> {
                            if (saved.failed()) {
                                handler.handle(Future.failedFuture(saved.cause()));
                                return;
                            }

                            handler.handle(Future.succeededFuture());
                        });
            });
        });
    }

    // Older active game sessions must be closed so only one game stays active.
    private void abortOldGames(Long lobbyId, Handler<AsyncResult<Void>> handler) {
        db.preparedQuery(ABORT_OLD_GAMES_SQL).execute(Tuple.of(lobbyId), query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            handler.handle(Future.succeededFuture());
        });
    }

    private void startSession(Long lobbyId, Handler<AsyncResult<JsonObject>> handler) {
        db.preparedQuery(START_GAME_SQL).execute(Tuple.of(lobbyId), query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            handler.handle(Future.succeededFuture(new JsonObject()
                    .put("message", "Spiel gestartet.")
                    .put("state", "COUNTDOWN")
                    .put("sessionId", lobbyId)));
        });
    }

    private void toggleReadyById(Long userId, Handler<AsyncResult<JsonObject>> handler) {
        getLobbyId(lobby -> {
            if (lobby.failed()) {
                handler.handle(Future.failedFuture(lobby.cause()));
                return;
            }

            db.preparedQuery(TOGGLE_READY_SQL).execute(Tuple.of(lobby.result(), userId), query -> {
                if (query.failed()) {
                    handler.handle(Future.failedFuture(query.cause()));
                    return;
                }

                handler.handle(Future.succeededFuture(new JsonObject()
                        .put("message", "Ready-Status aktualisiert.")));
            });
        });
    }

    private void loadConfig(Long lobbyId, Handler<AsyncResult<JsonObject>> handler) {
        db.preparedQuery(LOAD_CONFIG_SQL).execute(Tuple.of(lobbyId), session -> {
            if (session.failed()) {
                handler.handle(Future.failedFuture(session.cause()));
                return;
            }

            Iterator<Row> rows = session.result().iterator();
            if (!rows.hasNext()) {
                handler.handle(Future.failedFuture("Lobby-Session nicht gefunden."));
                return;
            }

            Row row = rows.next();
            JsonArray difficulties = new JsonArray();
            // The database stores enabled difficulties as three flags.
            // The frontend expects a simple string list like ["easy", "hard"].
            if (isTrue(row.getValue("allow_easy"))) difficulties.add("easy");
            if (isTrue(row.getValue("allow_medium"))) difficulties.add("medium");
            if (isTrue(row.getValue("allow_hard"))) difficulties.add("hard");

            db.preparedQuery(LOAD_CATEGORIES_SQL).execute(Tuple.of(lobbyId), categories -> {
                if (categories.failed()) {
                    handler.handle(Future.failedFuture(categories.cause()));
                    return;
                }

                JsonArray names = new JsonArray();
                for (Row categoryRow : categories.result()) {
                    names.add(categoryRow.getString("name"));
                }

                handler.handle(Future.succeededFuture(new JsonObject()
                        .put("questionCount", fromRoundLength(row.getString("round_length")))
                        .put("categories", names)
                        .put("difficulties", difficulties)));
            });
        });
    }

    private void getLobbyId(Handler<AsyncResult<Long>> handler) {
        db.query(FIND_LOBBY_SQL).execute(found -> {
            if (found.failed()) {
                handler.handle(Future.failedFuture(found.cause()));
                return;
            }

            Iterator<Row> rows = found.result().iterator();
            if (rows.hasNext()) {
                handler.handle(Future.succeededFuture(readLong(rows.next(), "id")));
                return;
            }

            // The system always works with one current lobby session.
            // If none exists yet, a new default lobby is created here.
            db.query(CREATE_LOBBY_SQL).execute(created -> {
                if (created.failed()) {
                    handler.handle(Future.failedFuture(created.cause()));
                    return;
                }

                db.query(FIND_LOBBY_SQL).execute(reloaded -> {
                    if (reloaded.failed()) {
                        handler.handle(Future.failedFuture(reloaded.cause()));
                        return;
                    }

                    Iterator<Row> reloadRows = reloaded.result().iterator();
                    if (!reloadRows.hasNext()) {
                        handler.handle(Future.failedFuture("Lobby-Session konnte nicht erstellt werden."));
                        return;
                    }

                    handler.handle(Future.succeededFuture(readLong(reloadRows.next(), "id")));
                });
            });
        });
    }

    private void findUserId(String username, Handler<AsyncResult<Long>> handler) {
        db.preparedQuery(FIND_USER_SQL).execute(Tuple.of(username), query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            Iterator<Row> rows = query.result().iterator();
            if (!rows.hasNext()) {
                handler.handle(Future.succeededFuture((Long) null));
                return;
            }

            handler.handle(Future.succeededFuture(readLong(rows.next(), "id")));
        });
    }

    private void getOrCreateUserId(String username, Handler<AsyncResult<Long>> handler) {
        findUserId(username, user -> {
            if (user.failed()) {
                handler.handle(Future.failedFuture(user.cause()));
                return;
            }
            if (user.result() != null) {
                handler.handle(Future.succeededFuture(user.result()));
                return;
            }

            // The lobby allows quick joining without a separate registration step.
            // If the username is unknown, a minimal user row is created.
            db.preparedQuery(CREATE_USER_SQL).execute(Tuple.of(username, "", username), created -> {
                if (created.failed()) {
                    handler.handle(Future.failedFuture(created.cause()));
                    return;
                }

                findUserId(username, handler);
            });
        });
    }

    private boolean hasText(JsonArray values, String expected) {
        for (Object value : values) {
            if (expected.equalsIgnoreCase(String.valueOf(value))) {
                return true;
            }
        }
        return false;
    }

    private boolean isTrue(Object value) {
        if (value instanceof Boolean bool) return bool;
        if (value instanceof Number number) return number.intValue() == 1;
        return false;
    }

    private String toRoundLength(Integer questionCount) {
        if (questionCount == null || questionCount == 5) return "Q5";
        if (questionCount == 10) return "Q10";
        if (questionCount == 20) return "Q20";
        return "Q5";
    }

    private int fromRoundLength(String roundLength) {
        if ("Q10".equalsIgnoreCase(roundLength)) return 10;
        if ("Q20".equalsIgnoreCase(roundLength)) return 20;
        return 5;
    }

    private int readInt(RowSet<Row> rows, String column) {
        Iterator<Row> iterator = rows.iterator();
        if (!iterator.hasNext()) {
            return 0;
        }
        return readInt(iterator.next(), column);
    }

    private int readInt(Row row, String column) {
        Number value = (Number) row.getValue(column);
        return value == null ? 0 : value.intValue();
    }

    private long readLong(Row row, String column) {
        Number value = (Number) row.getValue(column);
        return value.longValue();
    }
}
