package com.example.lobby;

import com.example.http.HttpController;
import com.example.lobby.DbHandler.LobbyDbHandler;
import io.vertx.core.Vertx;
import io.vertx.ext.web.Router;

public class LobbyController implements HttpController {
    private final LobbyDbHandler dbHandler;

    public LobbyController(Vertx vertx) {
        this.dbHandler = new LobbyDbHandler();
    }

    @Override
    public void registerRoutes(Router router) {
        // get lobby categories
        router.get("/api/lobby/categories").handler(dbHandler::handleCategoriesFromDb);
        // get lobby state and players
        router.get("/api/lobby/state").handler(dbHandler::handleStateFromDb);
        //  get lobby players
        router.get("/api/lobby/players").handler(dbHandler::handleStateFromDb);
        // join player to lobby and toggle ready status
        router.post("/api/lobby/join").handler(dbHandler::handleJoinPlayerInDb);
        // toggle ready status
        router.post("/api/lobby/toggle-ready").handler(dbHandler::handleToggleReadyInDb);
        // update config and start the game
        router.post("/api/lobby/config").handler(dbHandler::handleConfigUpdateInDb);
        router.post("/api/lobby/start").handler(dbHandler::handleStartInDb);
    }
}
