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





    }

    // Handler method to fetch categories
    private void handleCategoriesFromDb(RoutingContext ctx) {
        private string sql = "SELECT name FROM categories ORDER BY id ASC";
        // Execute the SQL query to fetch categories from the database
        jdbcPool.query(sql).execute(req -> {
                    if (req.failed()) {
                        logger.error("Kategorien konnten nicht geladen werden.", req.cause());
                        respondError(ctx, 500, "Kategorien konnten nicht geladen werden.");
                        return;
                    }
                    // Create a JSON array to hold the category names
                    JsonArray categories = new JsonArray();
                    for (Row row : ar.result()) {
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
                    .execute(Tuple.of(sessionAr.result()), playersAr -> {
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
                                    .put("sessionId", sessionAr.result())
                                    .put("userId", userAr.result()));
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


}