package com.example.lobby;

import com.example.database.DatabaseClient;
import io.vertx.core.AsyncResult;
import io.vertx.core.Vertx;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.eventbus.EventBus;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.jdbcclient.JDBCPool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;

import java.util.Iterator;

// Import SQL-Queries to interact with the database.
import static com.example.lobby.LobbySql.ABORT_OLD_GAMES_SQL;
import static com.example.lobby.LobbySql.ADD_CATEGORY_SQL;
import static com.example.lobby.LobbySql.CREATE_LOBBY_SQL;
import static com.example.lobby.LobbySql.CREATE_USER_SQL;
import static com.example.lobby.LobbySql.DELETE_CATEGORIES_SQL;
import static com.example.lobby.LobbySql.DELETE_SESSION_QUESTIONS_SQL;
import static com.example.lobby.LobbySql.FIND_ACTIVE_GAME_SQL;
import static com.example.lobby.LobbySql.FIND_LOBBY_SQL;
import static com.example.lobby.LobbySql.FIND_USER_BY_IDP_SQL;
import static com.example.lobby.LobbySql.FIND_USER_SQL;
import static com.example.lobby.LobbySql.FIND_USER_WITH_IDP_BY_USERNAME_SQL;
import static com.example.lobby.LobbySql.JOIN_LOBBY_SQL;
import static com.example.lobby.LobbySql.LEAVE_ACTIVE_SESSIONS_SQL;
import static com.example.lobby.LobbySql.LINK_USER_TO_IDP_SQL;
import static com.example.lobby.LobbySql.LOAD_CATEGORIES_SQL;
import static com.example.lobby.LobbySql.LOAD_CONFIG_SQL;
import static com.example.lobby.LobbySql.LOAD_PLAYERS_SQL;
import static com.example.lobby.LobbySql.MATCHING_QUESTIONS_SQL;
import static com.example.lobby.LobbySql.NOT_READY_SQL;
import static com.example.lobby.LobbySql.CREATE_USER_FROM_IDP_SQL;
import static com.example.lobby.LobbySql.SAVE_CONFIG_SQL;
import static com.example.lobby.LobbySql.SAVE_SESSION_QUESTIONS_SQL;
import static com.example.lobby.LobbySql.START_GAME_SQL;
import static com.example.lobby.LobbySql.TOGGLE_READY_SQL;

// Import helper methods needed for mapping database values and handling the countdown logic.
import static com.example.lobby.LobbyValueMapper.fromRoundLength;
import static com.example.lobby.LobbyValueMapper.hasText;
import static com.example.lobby.LobbyValueMapper.mapPlayer;
import static com.example.lobby.LobbyValueMapper.readInt;
import static com.example.lobby.LobbyValueMapper.readLong;
import static com.example.lobby.LobbyValueMapper.toRoundLength;
import static com.example.lobby.LobbyValueMapper.isTrue;

public class LobbyDbService {
    // The lobby countdown should wait 3 seconds before the game starts.
    private static final int COUNTDOWN_SECONDS = 3;

    private final JDBCPool db;
    private final EventBus eventBus;
    private volatile boolean idpBridgeSchemaChecked;

    // True while the 3 second countdown is running.
    private boolean countdownActive;

    // Stores when the countdown ends, so the frontend can show remaining seconds.
    private long countdownEndTimeMs;

    public LobbyDbService(Vertx vertx) {
        this.db = DatabaseClient.getInstance();
        this.eventBus = vertx.eventBus();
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
        // If the game already started, the lobby page should switch to the question page
        db.query(FIND_ACTIVE_GAME_SQL).execute(active -> {
            if (active.failed()) {
                handler.handle(Future.failedFuture(active.cause()));
                return;
            }

            if (active.result().iterator().hasNext()) {
                handler.handle(Future.succeededFuture(new JsonObject()
                        .put("state", "COUNTDOWN")
                        .put("countdownActive", false)
                        .put("countdownSeconds", 0)
                        .put("config", new JsonObject())
                        .put("players", new JsonArray())));
                return;
            }

            getLobbyId(lobby -> {
                if (lobby.failed()) {
                    handler.handle(Future.failedFuture(lobby.cause()));
                    return;
                }

                Long lobbyId = lobby.result();

                // If the countdown time is over, start the game now.
                if (isCountdownExpired()) {
                    startAfterCountdown(lobbyId, started -> loadLobbyStateAfterCountdown(lobbyId, handler));
                    return;
                }

                loadLobbyStateAfterCountdown(lobbyId, handler);
            });
        });
    }

    // Load the normal lobby state and add the current countdown info for the frontend.
    private void loadLobbyStateAfterCountdown(Long lobbyId, Handler<AsyncResult<JsonObject>> handler) {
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
                        .put("players", players.result())
                        .put("countdownActive", isCountdownRunning())
                        .put("countdownSeconds", isCountdownRunning() ? remainingCountdownSeconds() : 0)));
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
                rejoinFreshLobby(lobbyId, userId, username.trim(), handler);
            });
        });
    }

    // Join using an authenticated IdP account and bridge it to the local game user table.
    public void joinPlayerByIdpUser(String idpUserId, String username, Handler<AsyncResult<JsonObject>> handler) {
        if (idpUserId == null || idpUserId.isBlank() || username == null || username.isBlank()) {
            handler.handle(Future.failedFuture("Token-Benutzerdaten sind unvollstaendig."));
            return;
        }

        ensureIdpBridgeSchema(schema -> {
            if (schema.failed()) {
                handler.handle(Future.failedFuture(schema.cause()));
                return;
            }

            getOrCreateUserIdFromIdp(idpUserId.trim(), username.trim(), user -> {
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
                    rejoinFreshLobby(lobbyId, userId, username, handler);
                });
            });
        });
    }

    // Remove an authenticated player from all active sessions.
    public void leavePlayerByIdpUser(String idpUserId, Handler<AsyncResult<Void>> handler) {
        if (idpUserId == null || idpUserId.isBlank()) {
            handler.handle(Future.failedFuture("idpUserId is required."));
            return;
        }

        ensureIdpBridgeSchema(schema -> {
            if (schema.failed()) {
                handler.handle(Future.failedFuture(schema.cause()));
                return;
            }

            findUserIdByIdpUserId(idpUserId.trim(), user -> {
                if (user.failed()) {
                    handler.handle(Future.failedFuture(user.cause()));
                    return;
                }

                Long userId = user.result();
                if (userId == null) {
                    handler.handle(Future.succeededFuture());
                    return;
                }

                db.preparedQuery(LEAVE_ACTIVE_SESSIONS_SQL).execute(Tuple.of(userId), left -> {
                    if (left.failed()) {
                        handler.handle(Future.failedFuture(left.cause()));
                        return;
                    }

                    handler.handle(Future.succeededFuture());
                });
            });
        });
    }

    // The player is removed from all active sessions first to ensure a clean state before joining the lobby.
    private void rejoinFreshLobby(Long lobbyId, Long userId, String username,
                                  Handler<AsyncResult<JsonObject>> handler) {
        leavePlayerByLocalUserId(userId, left -> {
            if (left.failed()) {
                handler.handle(Future.failedFuture(left.cause()));
                return;
            }

            // After leaving all sessions, the player can join the lobby again with a clean state.
            db.preparedQuery(JOIN_LOBBY_SQL).execute(Tuple.of(lobbyId, userId), join -> {
                if (join.failed()) {
                    handler.handle(Future.failedFuture(join.cause()));
                    return;
                }

                handler.handle(Future.succeededFuture(new JsonObject()
                        .put("message", "Spieler in Lobby registriert.")
                        .put("sessionId", lobbyId)
                        .put("userId", userId)
                        .put("username", username)));
            });
        });
    }

    // The player is removed from all active sessions to ensure they are not still marked as ready in an old session.
    private void leavePlayerByLocalUserId(Long userId, Handler<AsyncResult<Void>> handler) {
        if (userId == null) {
            handler.handle(Future.succeededFuture());
            return;
        }

        db.preparedQuery(LEAVE_ACTIVE_SESSIONS_SQL).execute(Tuple.of(userId), left -> {
            if (left.failed()) {
                handler.handle(Future.failedFuture(left.cause()));
                return;
            }

            handler.handle(Future.succeededFuture());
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

    // The game should only start when all active players are ready.
    // First a small 3 second countdown starts.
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

                    synchronized (this) {
                        // Do not start another countdown while one is already running.
                        if (isCountdownRunning()) {
                            handler.handle(Future.succeededFuture(new JsonObject()
                                    .put("message", "Countdown laeuft bereits.")
                                    .put("countdownActive", true)
                                    .put("countdownSeconds", remainingCountdownSeconds())));
                            return;
                        }

                        countdownActive = true;
                        countdownEndTimeMs = System.currentTimeMillis() + (COUNTDOWN_SECONDS * 1000L);
                    }

                    handler.handle(Future.succeededFuture(new JsonObject()
                            .put("message", "3-Sekunden-Countdown gestartet.")
                            .put("countdownActive", true)
                            .put("countdownSeconds", COUNTDOWN_SECONDS)));
                });
            });
        });
    }

    // This method is called after 3 seconds.
    // The game only starts if everyone is still ready.
    private void startAfterCountdown(Long lobbyId, Handler<AsyncResult<Void>> handler) {
        ensureAllReady(lobbyId, ready -> {
            if (ready.failed()) {
                clearCountdown();
                handler.handle(Future.succeededFuture());
                return;
            }

            ensureEnoughQuestions(lobbyId, questions -> {
                if (questions.failed()) {
                    clearCountdown();
                    handler.handle(Future.succeededFuture());
                    return;
                }

                abortOldGames(lobbyId, aborted -> {
                    if (aborted.failed()) {
                        clearCountdown();
                        handler.handle(Future.succeededFuture());
                        return;
                    }

                    saveSessionQuestions(lobbyId, saved -> {
                        if (saved.failed()) {
                            clearCountdown();
                            handler.handle(Future.succeededFuture());
                            return;
                        }

                        startSession(lobbyId, started -> {
                            clearCountdown();
                            if (started.succeeded()) {
                                eventBus.publish("game.session.started", new JsonObject()
                                        .put("sessionId", lobbyId));
                            }
                            handler.handle(Future.succeededFuture());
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

                // If someone is no longer ready, a running countdown must stop.
                countNotReady(lobby.result(), count -> {
                    if (count.failed()) {
                        handler.handle(Future.failedFuture(count.cause()));
                        return;
                    }

                    if (count.result() > 0) {
                        cancelCountdown();
                    }

                    handler.handle(Future.succeededFuture(new JsonObject()
                            .put("message", "Ready-Status aktualisiert.")));
                });
            });
        });
    }

    // The countdown is only active if it was started and the end time is in the future.
    private synchronized boolean isCountdownRunning() {
        return countdownActive && countdownEndTimeMs > System.currentTimeMillis();
    }

    // The countdown is expired if it was started and the end time is in the past.
    private synchronized boolean isCountdownExpired() {
        return countdownActive && countdownEndTimeMs <= System.currentTimeMillis();
    }

    // The remaining seconds are calculated from the current time and the countdown end time.
    private synchronized int remainingCountdownSeconds() {
        long remainingMs = Math.max(0L, countdownEndTimeMs - System.currentTimeMillis());
        return (int) Math.max(1L, Math.ceil(remainingMs / 1000.0));
    }

    // Canceling the countdown when someone toggles back to not ready
    private synchronized void cancelCountdown() {
        clearCountdown();
    }

    // Clear the countdown state after the game starts or when the countdown is canceled.
    private synchronized void clearCountdown() {
        countdownActive = false;
        countdownEndTimeMs = 0L;
    }

    // Load the current lobby config for the frontend.
    // This includes question count, difficulties and selected categories.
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

    // The lobby session is loaded by its state "LOBBY". If no session exists yet, a new one is created.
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

    // Usernames are unique in the system. If a username is not found, null is returned.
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

    // If the username is not taken yet, a new user is created with a minimal user row.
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

    // Bridge the IdP user UUID to one local MariaDB user row.
    private void getOrCreateUserIdFromIdp(String idpUserId, String username, Handler<AsyncResult<Long>> handler) {
        findUserIdByIdpUserId(idpUserId, foundByIdp -> {
            if (foundByIdp.failed()) {
                handler.handle(Future.failedFuture(foundByIdp.cause()));
                return;
            }
            if (foundByIdp.result() != null) {
                handler.handle(Future.succeededFuture(foundByIdp.result()));
                return;
            }

            findUserWithIdpByUsername(username, foundByUsername -> {
                if (foundByUsername.failed()) {
                    handler.handle(Future.failedFuture(foundByUsername.cause()));
                    return;
                }

                JsonObject existing = foundByUsername.result();
                if (existing == null) {
                    db.preparedQuery(CREATE_USER_FROM_IDP_SQL).execute(Tuple.of(username, "", username, idpUserId), created -> {
                        if (created.failed()) {
                            handler.handle(Future.failedFuture(created.cause()));
                            return;
                        }
                        findUserIdByIdpUserId(idpUserId, handler);
                    });
                    return;
                }

                Long userId = existing.getLong("id");
                String existingIdpUserId = existing.getString("idpUserId");

                if (existingIdpUserId == null || existingIdpUserId.isBlank()) {
                    db.preparedQuery(LINK_USER_TO_IDP_SQL).execute(Tuple.of(idpUserId, userId), linked -> {
                        if (linked.failed()) {
                            handler.handle(Future.failedFuture(linked.cause()));
                            return;
                        }
                        handler.handle(Future.succeededFuture(userId));
                    });
                    return;
                }

                if (idpUserId.equals(existingIdpUserId)) {
                    handler.handle(Future.succeededFuture(userId));
                    return;
                }

                handler.handle(Future.failedFuture("Benutzername ist bereits mit einem anderen Account verknuepft."));
            });
        });
    }

    private void findUserIdByIdpUserId(String idpUserId, Handler<AsyncResult<Long>> handler) {
        db.preparedQuery(FIND_USER_BY_IDP_SQL).execute(Tuple.of(idpUserId), query -> {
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

    private void findUserWithIdpByUsername(String username, Handler<AsyncResult<JsonObject>> handler) {
        db.preparedQuery(FIND_USER_WITH_IDP_BY_USERNAME_SQL).execute(Tuple.of(username), query -> {
            if (query.failed()) {
                handler.handle(Future.failedFuture(query.cause()));
                return;
            }

            Iterator<Row> rows = query.result().iterator();
            if (!rows.hasNext()) {
                handler.handle(Future.succeededFuture((JsonObject) null));
                return;
            }

            Row row = rows.next();
            handler.handle(Future.succeededFuture(new JsonObject()
                .put("id", readLong(row, "id"))
                .put("idpUserId", row.getString("idp_user_id"))));
        });
    }

    private void ensureIdpBridgeSchema(Handler<AsyncResult<Void>> handler) {
        if (idpBridgeSchemaChecked) {
            handler.handle(Future.succeededFuture());
            return;
        }

        db.query("ALTER TABLE users ADD COLUMN idp_user_id CHAR(36) NULL").execute(addColumn -> {
            if (addColumn.failed() && !isIgnorableSchemaError(addColumn.cause(), "duplicate column")) {
                handler.handle(Future.failedFuture(addColumn.cause()));
                return;
            }

            db.query("ALTER TABLE users ADD UNIQUE KEY uq_users_idp_user_id (idp_user_id)").execute(addIndex -> {
                if (addIndex.failed() && !isIgnorableSchemaError(addIndex.cause(), "duplicate key name")) {
                    handler.handle(Future.failedFuture(addIndex.cause()));
                    return;
                }

                idpBridgeSchemaChecked = true;
                handler.handle(Future.succeededFuture());
            });
        });
    }

    private boolean isIgnorableSchemaError(Throwable cause, String pattern) {
        if (cause == null || cause.getMessage() == null) {
            return false;
        }
        return cause.getMessage().toLowerCase().contains(pattern);
    }
}
