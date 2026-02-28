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

    }


}