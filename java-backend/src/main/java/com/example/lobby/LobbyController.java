package com.example.lobby;

import com.example.database.DatabaseClient;
import com.example.http.HttpController;
import io.vertx.core.AsyncResult;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.json.DecodeException;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.jdbcclient.JDBCPool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.RowSet;
import io.vertx.sqlclient.Tuple;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Iterator;

public class LobbyController implements HttpController {
    // Logger for logging information and errors
    private static final Logger logger = LoggerFactory.getLogger(LobbyController.class);

    // LobbyService to handle business logic
    private final LobbyService lobbyService;
    private final JDBCPool jdbcPool;

    public LobbyController(Vertx vertx) {
        // Initialize the LobbyService and database connection pool
        this.lobbyService = new LobbyService();
        this.jdbcPool = DatabaseClient.getInstance();
    }

    @Override
    public void registerRoutes(Router router) {
        // Register the route for fetching lobby categories
        router.get("/api/lobby/categories").handler(this::handleCategoriesFromDb);
        // Register the route for fetching players in the lobby
        router.get("/api/lobby/players").handler(this::handlePlayersFromDb);
        // Register the route for joining a player to the lobby
        router.post("/api/lobby/players/join").handler(this::handleJoinPlayerInDb);
        // Register the route for toggling a player's ready status in the lobby
        router.post("/api/lobby/players/toggle-ready").handler(this::handleToggleReadyInDb);

        // Lobby Routes
        router.get("/api/lobby/state").handler(this::handleState);
        router.post("/api/lobby/join").handler(this::handleJoin);
        router.post("/api/lobby/toggle-ready").handler(this::handleToggleReady);
        router.post("/api/lobby/controller/select").handler(this::handleControllerSelect);
        router.post("/api/lobby/rfid").handler(this::handleRfid);
        router.post("/api/lobby/config").handler(this::handleConfigUpdate);
        router.post("/api/lobby/start").handler(this::handleStart);

    }

    // Handler method to fetch categories
    private void handleCategoriesFromDb(RoutingContext ctx) {
        String sql = "SELECT name FROM categories ORDER BY id ASC";
        // Execute the SQL query to fetch categories from the database
        jdbcPool.query(sql).execute(req -> {
                    if (req.failed()) {
                        logger.error("Kategorien konnten nicht geladen werden.", req.cause());
                        respondError(ctx, 500, "Kategorien konnten nicht geladen werden.");
                        return;
                    }
                    // Create a JSON array to hold the category names
                    JsonArray categories = new JsonArray();
                    for (Row row : req.result()) {
                        categories.add(row.getString("name"));
                    }

                    respondJson(ctx, 200, new JsonObject().put("categories", categories));
                });
    }

    // Handler method to fetch players in the lobby
    private void handlePlayersFromDb(RoutingContext ctx) {
        // First, find or create the lobby session for the current user
        findOrCreateLobbySession(sessionRes -> {
            if (sessionRes.failed()) {
                respondError(ctx, 500, "Lobby-Session konnte nicht ermittelt werden.");
                return;
            }

            // Fetch player information for the current lobby session, including their readiness, controller info, and best score
            String sql = """
                    SELECT u.id AS user_id,
                        COALESCE(u.display_name, u.username) AS username,
                        gsp.is_ready AS is_ready,
                        c.controller_id AS controller_id,
                        0 AS disconnected,
                        COALESCE(h.best_points, 0) AS score
                    FROM game_session_players gsp
                    JOIN users u ON u.id = gsp.user_id
                    LEFT JOIN controllers c ON c.id = gsp.controller_id
                    LEFT JOIN (
                        SELECT user_id, MAX(total_points) AS best_points
                        FROM highscores
                        GROUP BY user_id
                    ) h ON h.user_id = u.id
                    WHERE gsp.game_session_id = ?
                    ORDER BY gsp.joined_at ASC
                    """;

            // Execute the SQL query to fetch player information for the current lobby session
            jdbcPool.preparedQuery(sql)
                    .execute(Tuple.of(sessionRes.result()), playersAr -> {
                        if (playersAr.failed()) {
                            respondError(ctx, 500, "Spieler konnten nicht geladen werden.");
                            return;
                        }


                        JsonArray players = new JsonArray();
                        // Iterate through the result set and build a JSON array of player information
                        for (Row row : playersAr.result()) {
                            Object readyValue = row.getValue("is_ready");
                            boolean ready = readyValue instanceof Boolean
                                    ? (Boolean) readyValue
                                    : ((Number) readyValue).intValue() == 1;

                            Number scoreValue = (Number) row.getValue("score");
                            players.add(new JsonObject()
                                    .put("userId", row.getLong("user_id"))
                                    .put("username", row.getString("username"))
                                    .put("ready", ready)
                                    .put("controllerId", row.getString("controller_id"))
                                    .put("disconnected", false)
                                    .put("score", scoreValue == null ? 0 : scoreValue.doubleValue()));
                        }

                        respondJson(ctx, 200, new JsonObject()
                                .put("state", "LOBBY")
                                .put("players", players));
                    });
        });
    }

    // Handler method to join a player to the lobby
    private void handleJoinPlayerInDb(RoutingContext ctx) {
        JsonObject body = parseBody(ctx);
        if (body == null) return;
        // Validate that the username is provided in the request body
        String username = body.getString("username");
        if (username == null || username.isBlank()) {
            respondError(ctx, 400, "username fehlt.");
            return;
        }
        // Find or create the user in the database based on the provided username
        findOrCreateUser(username.trim(), userRes -> {
            if (userRes.failed()) {
                respondError(ctx, 500, "Spieler konnte nicht angelegt werden.");
                return;
            }

            // find or create the lobby session for the current user
            findOrCreateLobbySession(sessionRes -> {
                if (sessionRes.failed()) {
                    respondError(ctx, 500, "Lobby-Session konnte nicht ermittelt werden.");
                    return;
                }

                // Insert the player to the lobby seeion via prepared statement
                jdbcPool.preparedQuery("INSERT IGNORE INTO game_session_players (game_session_id, user_id, is_ready) VALUES (?, ?, 0)")
                        .execute(Tuple.of(sessionRes.result(), userRes.result()), insertRes -> {
                            if (insertRes.failed()) {
                                respondError(ctx, 500, "Spieler konnte der Lobby nicht beitreten.");
                                return;
                            }

                            // Respond with a success message and the session and user IDs
                            respondJson(ctx, 200, new JsonObject()
                                    .put("message", "Spieler in Lobby registriert.")
                                    .put("sessionId", sessionRes.result())
                                    .put("userId", userRes.result()));
                        });
            });
        });
    }

    // Handler method to toggle a player's ready status in the lobby
    private void handleToggleReadyInDb(RoutingContext ctx) {
        JsonObject body = parseBody(ctx);
        if (body == null) return;

        String username = body.getString("username");
        if (username == null || username.isBlank()) {
            respondError(ctx, 400, "username fehlt.");
            return;
        }

        findUserId(username.trim(), userRes -> {
            if (userRes.failed() || userRes.result() == null) {
                respondError(ctx, 404, "Spieler nicht gefunden.");
                return;
            }

            findOrCreateLobbySession(sessionRes -> {
                if (sessionRes.failed()) {
                    respondError(ctx, 500, "Lobby-Session konnte nicht ermittelt werden.");
                    return;
                }

                String sql = """
                        UPDATE game_session_players
                        SET is_ready = CASE WHEN is_ready = 1 THEN 0 ELSE 1 END
                        WHERE game_session_id = ? AND user_id = ?
                        """;

                jdbcPool.preparedQuery(sql)
                        .execute(Tuple.of(sessionRes.result(), userRes.result()), updateRes -> {
                            if (updateRes.failed()) {
                                respondError(ctx, 500, "Ready-Status konnte nicht aktualisiert werden.");
                                return;
                            }

                            respondJson(ctx, 200, new JsonObject().put("message", "Ready-Status aktualisiert."));
                        });
            });
        });
    }

    private JsonObject parseBody(RoutingContext ctx) {
        try {
            return ctx.body().asJsonObject();
        } catch (RuntimeException ex) {
            logger.warn("Ungueltiger Request-Body: {}", ex.getMessage());
            respondError(ctx, 400, "Ungueltiger JSON-Body.");
            return null;
        }
    }

    private void respondJson(RoutingContext ctx, int statusCode, JsonObject payload) {
        ctx.response()
                .setStatusCode(statusCode)
                .putHeader("Content-Type", "application/json")
                .end(payload.encode());
    }

    private void respondError(RoutingContext ctx, int statusCode, String message) {
        respondJson(ctx, statusCode, new JsonObject().put("error", message));
    }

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

    // Handler method to fetch the current state of the lobby
    private void handleState(RoutingContext ctx) {
        String playerId = ctx.request().getParam("playerId");
        respondJson(ctx, 200, lobbyService.state(playerId));
    }

    // Handler method to join the lobby
    private void handleJoin(RoutingContext ctx) {
        JsonObject body = parseBody(ctx);
        if (body == null) return;

        try {
            String name = body.getString("name");
            respondJson(ctx, 200, lobbyService.join(name));
        } catch (RuntimeException ex) {
            logger.warn("Join fehlgeschlagen: {}", ex.getMessage());
            respondError(ctx, 400, ex.getMessage());
        }
    }

    // Handler method to toggle a player's ready status in the lobby
    private void handleToggleReady(RoutingContext ctx) {
        JsonObject body = parseBody(ctx);
        if (body == null) return;

        try {
            String playerId = body.getString("playerId");
            respondJson(ctx, 200, lobbyService.toggleReady(playerId));
        } catch (RuntimeException ex) {
            logger.warn("Toggle Ready fehlgeschlagen: {}", ex.getMessage());
            respondError(ctx, 400, ex.getMessage());
        }
    }

    // Handler method to select a controller for a player in the lobby
    private void handleControllerSelect(RoutingContext ctx) {
        JsonObject body = parseBody(ctx);
        if (body == null) return;

        try {
            String playerId = body.getString("playerId");
            String controllerId = body.getString("controllerId");
            respondJson(ctx, 200, lobbyService.assignController(playerId, controllerId));
        } catch (IllegalStateException ex) {
            respondError(ctx, 409, ex.getMessage());
        } catch (RuntimeException ex) {
            logger.warn("Controller Auswahl fehlgeschlagen: {}", ex.getMessage());
            respondError(ctx, 400, ex.getMessage());
        }
    }
    // Handler method to handle RFID interactions in the lobby
    private void handleRfid(RoutingContext ctx) {
        JsonObject body = parseBody(ctx);
        if (body == null) return;

        try {
            String playerId = body.getString("playerId");
            String rfid = body.getString("rfid", "");
            respondJson(ctx, 200, lobbyService.setRfid(playerId, rfid));
        } catch (RuntimeException ex) {
            logger.warn("RFID speichern fehlgeschlagen: {}", ex.getMessage());
            respondError(ctx, 400, ex.getMessage());
        }
    }

    // Handler method to start the game from the lobby
    private void handleConfigUpdate(RoutingContext ctx) {
        JsonObject body = parseBody(ctx);
        if (body == null) return;

        try {
            String playerId = body.getString("playerId");
            JsonObject config = body.getJsonObject("config", new JsonObject());
            respondJson(ctx, 200, lobbyService.updateConfig(config, playerId));
        } catch (RuntimeException ex) {
            logger.warn("Config Update fehlgeschlagen: {}", ex.getMessage());
            respondError(ctx, 400, ex.getMessage());
        }
    }

    // Handler method to start the game from the lobby
    private void handleStart(RoutingContext ctx) {
        try {
            respondJson(ctx, 200, lobbyService.start());
        } catch (RuntimeException ex) {
            logger.warn("Spielstart fehlgeschlagen: {}", ex.getMessage());
            respondError(ctx, 400, ex.getMessage());
        }
    }
}