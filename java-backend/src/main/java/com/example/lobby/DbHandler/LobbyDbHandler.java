package com.example.lobby.DbHandler;

import com.example.http.HttpResponseUtil;
import com.example.lobby.LobbyRepository;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class LobbyDbHandler {
    // Logger for error handling and debugging
    private static final Logger logger = LoggerFactory.getLogger(LobbyDbHandler.class);

    // Repository instance to interact with the database
    private final LobbyRepository repository;

    public LobbyDbHandler() { this.repository = new LobbyRepository(); }

    // Handler method to fetch categories
    public void handleCategoriesFromDb(RoutingContext ctx) {
        repository.fetchCategories(result -> {
            if (result.failed()) {
                logger.error("Kategorien konnten nicht geladen werden.", result.cause());
                HttpResponseUtil.respondError(ctx, 500, "Kategorien konnten nicht geladen werden.");
                return;
            }

            HttpResponseUtil.respondJson(ctx, 200, new JsonObject().put("categories", result.result()));
        });
    }

    // Handler method to fetch the current state of the lobby
    public void handleStateFromDb(RoutingContext ctx) {
        repository.fetchLobbyState(result -> {
            if (result.failed()) {
                logger.error("Lobby-Zustand konnte nicht geladen werden.", result.cause());
                HttpResponseUtil.respondError(ctx, 500, "Lobby-Zustand konnte nicht geladen werden.");
                return;
            }

            HttpResponseUtil.respondJson(ctx, 200, result.result());
        });
    }

    // Handler method to join a player to the lobby
    public void handleJoinPlayerInDb(RoutingContext ctx) {
        JsonObject body = HttpResponseUtil.parseBody(ctx, logger);
        if (body == null) return;

        String username = body.getString("username", body.getString("name"));
        if (username == null || username.isBlank()) {
            HttpResponseUtil.respondError(ctx, 400, "username fehlt.");
            return;
        }

        repository.joinPlayer(username, result -> {
            if (result.failed()) {
                logger.error("Spieler konnte nicht angelegt werden.", result.cause());
                HttpResponseUtil.respondError(ctx, 500, "Spieler konnte nicht angelegt werden.");
                return;
            }

            HttpResponseUtil.respondJson(ctx, 200, result.result());
        });
    }

    // Handler method to toggle a player's ready status in the lobby
    public void handleToggleReadyInDb(RoutingContext ctx) {
        JsonObject body = HttpResponseUtil.parseBody(ctx, logger);
        if (body == null) return;

        String username = body.getString("username", body.getString("name"));
        Long userId = body.getValue("userId") == null ? null : body.getLong("userId");

        if ((username == null || username.isBlank()) && userId == null) {
            HttpResponseUtil.respondError(ctx, 400, "username fehlt.");
            return;
        }

        repository.toggleReady(username, userId, result -> {
            if (result.failed()) {
                String message = "Spieler nicht gefunden.".equals(result.cause().getMessage())
                        ? "Spieler nicht gefunden."
                        : "Ready-Status konnte nicht aktualisiert werden.";
                HttpResponseUtil.respondError(ctx, "Spieler nicht gefunden.".equals(message) ? 404 : 500, message);
                return;
            }

            HttpResponseUtil.respondJson(ctx, 200, result.result());
        });
    }

    // Handler method to update the lobby config in the database
    public void handleConfigUpdateInDb(RoutingContext ctx) {
        JsonObject body = HttpResponseUtil.parseBody(ctx, logger);
        if (body == null) return;

        JsonObject config = body.getJsonObject("config");
        if (config == null) {
            HttpResponseUtil.respondError(ctx, 400, "config fehlt.");
            return;
        }

        repository.updateConfig(config, result -> {
            if (result.failed()) {
                String message = result.cause().getMessage();
                int statusCode = "Mindestens eine Schwierigkeit muss aktiviert sein.".equals(message) ? 400 : 500;
                HttpResponseUtil.respondError(ctx, statusCode, message);
                return;
            }

            HttpResponseUtil.respondJson(ctx, 200, result.result());
        });
    }

    // Handler method to start the game from the lobby
    public void handleStartInDb(RoutingContext ctx) {
        repository.startGame(result -> {
            if (result.failed()) {
                String message = result.cause().getMessage();
                int statusCode = ("Nicht alle Spieler sind ready.".equals(message)
                        || "Zu wenig Fragen für die aktuelle Lobby-Konfiguration.".equals(message)) ? 400 : 500;
                HttpResponseUtil.respondError(ctx, statusCode, message);
                return;
            }

            HttpResponseUtil.respondJson(ctx, 200, result.result());
        });
    }
}
