package com.example.lobby.DbHandler;

import com.example.database.DatabaseClient;
import io.vertx.core.AsyncResult;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import io.vertx.jdbcclient.JDBCPool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Iterator;

public class LobbyDbHandler {
    private static final Logger logger = LoggerFactory.getLogger(LobbyDbHandler.class);
    private final JDBCPool jdbcPool;

    public LobbyDbHandler() {
        this.jdbcPool = DatabaseClient.getInstance();
    }

    // Handler method to fetch categories
    public void handleCategoriesFromDb(RoutingContext ctx) {
        String sql = "SELECT name FROM categories ORDER BY id ASC";
        jdbcPool.query(sql).execute(req -> {
            if (req.failed()) {
                logger.error("Kategorien konnten nicht geladen werden.", req.cause());
                respondError(ctx, 500, "Kategorien konnten nicht geladen werden.");
                return;
            }

            JsonArray categories = new JsonArray();
            for (Row row : req.result()) {
                categories.add(row.getString("name"));
            }

            respondJson(ctx, 200, new JsonObject().put("categories", categories));
        });
    }

    // Handler method to fetch the current state of the lobby
    public void handleStateFromDb(RoutingContext ctx) {
        findOrCreateLobbySession(sessionRes -> {
            if (sessionRes.failed()) {
                respondError(ctx, 500, "Lobby-Session konnte nicht ermittelt werden.");
                return;
            }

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

            jdbcPool.preparedQuery(sql)
                    .execute(Tuple.of(sessionRes.result()), playersAr -> {
                        if (playersAr.failed()) {
                            respondError(ctx, 500, "Spieler konnten nicht geladen werden.");
                            return;
                        }

                        JsonArray players = new JsonArray();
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
    public void handleJoinPlayerInDb(RoutingContext ctx) {
        JsonObject body = parseBody(ctx);
        if (body == null) return;

        String username = body.getString("username", body.getString("name"));
        if (username == null || username.isBlank()) {
            respondError(ctx, 400, "username fehlt.");
            return;
        }

        findOrCreateUser(username.trim(), userRes -> {
            if (userRes.failed()) {
                respondError(ctx, 500, "Spieler konnte nicht angelegt werden.");
                return;
            }

            findOrCreateLobbySession(sessionRes -> {
                if (sessionRes.failed()) {
                    respondError(ctx, 500, "Lobby-Session konnte nicht ermittelt werden.");
                    return;
                }

                jdbcPool.preparedQuery("INSERT IGNORE INTO game_session_players (game_session_id, user_id, is_ready) VALUES (?, ?, 0)")
                        .execute(Tuple.of(sessionRes.result(), userRes.result()), insertRes -> {
                            if (insertRes.failed()) {
                                respondError(ctx, 500, "Spieler konnte der Lobby nicht beitreten.");
                                return;
                            }

                            respondJson(ctx, 200, new JsonObject()
                                    .put("message", "Spieler in Lobby registriert.")
                                    .put("sessionId", sessionRes.result())
                                    .put("userId", userRes.result()));
                        });
            });
        });
    }

    // Handler method to toggle a player's ready status in the lobby
    public void handleToggleReadyInDb(RoutingContext ctx) {
        JsonObject body = parseBody(ctx);
        if (body == null) return;

        String username = body.getString("username", body.getString("name"));
        if ((username == null || username.isBlank()) && body.getValue("userId") != null) {
            toggleReadyByUserId(body.getLong("userId"), ctx);
            return;
        }

        if (username == null || username.isBlank()) {
            respondError(ctx, 400, "username fehlt.");
            return;
        }

        findUserId(username.trim(), userRes -> {
            if (userRes.failed() || userRes.result() == null) {
                respondError(ctx, 404, "Spieler nicht gefunden.");
                return;
            }

            toggleReadyByUserId(userRes.result(), ctx);
        });
    }

    private void toggleReadyByUserId(Long userId, RoutingContext ctx) {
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
                    .execute(Tuple.of(sessionRes.result(), userId), updateRes -> {
                        if (updateRes.failed()) {
                            respondError(ctx, 500, "Ready-Status konnte nicht aktualisiert werden.");
                            return;
                        }

                        respondJson(ctx, 200, new JsonObject().put("message", "Ready-Status aktualisiert."));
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
}
