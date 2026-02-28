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

    }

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


}