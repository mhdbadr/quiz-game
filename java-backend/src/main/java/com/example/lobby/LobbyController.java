package com.example.lobby;

import com.example.http.HttpController;
import com.example.lobby.DbHandler.LobbyDbHandler;
import io.vertx.core.Vertx;
import io.vertx.ext.web.Router;

// LobbyController is responsible for handling all lobby-related HTTP requests and delegating
// them to the LobbyDbHandler for database operations.
public class LobbyController implements HttpController {
    private final LobbyDbHandler dbHandler;

    public LobbyController(Vertx vertx) {
        this.dbHandler = new LobbyDbHandler(vertx);
    }

    @Override
    public void registerRoutes(Router router) {
        // get lobby categories
        router.get("/api/lobby/categories").handler(dbHandler::handleCategoriesFromDb);
        // get lobby state and players
        router.get("/api/lobby/state").handler(dbHandler::handleStateFromDb);
        //  get lobby players
        router.get("/api/lobby/players").handler(dbHandler::handleStateFromDb);
        // join via authenticated token user (IdP bridge)
        router.post("/api/lobby/join/me").handler(dbHandler::handleJoinAuthorizedInDb);
        // leave all active sessions for the authenticated user
        router.post("/api/lobby/leave/me").handler(dbHandler::handleLeaveAuthorizedInDb);
        // join player to lobby and toggle ready status
        router.post("/api/lobby/join").handler(dbHandler::handleJoinPlayerInDb);
        // toggle ready status
        router.post("/api/lobby/toggle-ready").handler(dbHandler::handleToggleReadyInDb);
        // update config
        router.post("/api/lobby/config").handler(dbHandler::handleConfigUpdateInDb);
        // start the game
        router.post("/api/lobby/start").handler(dbHandler::handleStartInDb);
    }
}
