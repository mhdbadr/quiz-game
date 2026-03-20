package com.example.lobby.DbHandler;

import com.example.http.HttpResponseUtil;
import com.example.lobby.LobbyDbService;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

public class LobbyDbHandler {
    // Logger for error handling and debugging
    private static final Logger logger = LoggerFactory.getLogger(LobbyDbHandler.class);
    private static final String TOKEN_TYPE_BEARER = "Bearer";
    private static final String DEFAULT_IDP_AUTH_ME_URL = "http://idp:8080/api/v1/auth/me";

    // DbService instance to interact with the database
    private final LobbyDbService dbService;
    private final HttpClient httpClient;
    private final String idpAuthMeUrl;

    public LobbyDbHandler(Vertx vertx) {
        this.dbService = new LobbyDbService(vertx);
        this.httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();
        this.idpAuthMeUrl = resolveIdpAuthMeUrl();
    }

    // Handler method to fetch categories
    public void handleCategoriesFromDb(RoutingContext ctx) {
        dbService.fetchCategories(result -> {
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
        dbService.fetchLobbyState(result -> {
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

        dbService.joinPlayer(username, result -> {
            if (result.failed()) {
                logger.error("Spieler konnte nicht angelegt werden.", result.cause());
                HttpResponseUtil.respondError(ctx, 500, "Spieler konnte nicht angelegt werden.");
                return;
            }

            HttpResponseUtil.respondJson(ctx, 200, result.result());
        });
    }

    // Join lobby with authenticated IdP user and bridge account to local MariaDB user.
    public void handleJoinAuthorizedInDb(RoutingContext ctx) {
        var authorizedUser = resolveAuthorizedUser(ctx);
        if (authorizedUser == null) {
            return;
        }

        dbService.joinPlayerByIdpUser(authorizedUser.idpUserId(), authorizedUser.username(), result -> {
            if (result.failed()) {
                String message = result.cause().getMessage();
                if ("Benutzername ist bereits mit einem anderen Account verknuepft.".equals(message)) {
                    HttpResponseUtil.respondError(ctx, 409, message);
                    return;
                }
                logger.error("Autorisierter Join fehlgeschlagen.", result.cause());
                HttpResponseUtil.respondError(ctx, 500, "Spieler konnte nicht angelegt werden.");
                return;
            }

            HttpResponseUtil.respondJson(ctx, 200, result.result());
        });
    }

    // Remove the authenticated user from all active lobby/game sessions.
    public void handleLeaveAuthorizedInDb(RoutingContext ctx) {
        var authorizedUser = resolveAuthorizedUser(ctx);
        if (authorizedUser == null) {
            return;
        }

        dbService.leavePlayerByIdpUser(authorizedUser.idpUserId(), result -> {
            if (result.failed()) {
                logger.error("Autorisierter Leave fehlgeschlagen.", result.cause());
                HttpResponseUtil.respondError(ctx, 500, "Spieler konnte aktive Sessions nicht verlassen.");
                return;
            }

            HttpResponseUtil.respondJson(ctx, 200, new JsonObject().put("message", "Aktive Sessions verlassen."));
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

        dbService.toggleReady(username, userId, result -> {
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

        dbService.updateConfig(config, result -> {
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
        dbService.startGame(result -> {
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

    private String resolveIdpAuthMeUrl() {
        var explicit = System.getenv("IDP_AUTH_ME_URL");
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim();
        }

        var idpBaseUrl = System.getenv("IDP_BASE_URL");
        if (idpBaseUrl != null && !idpBaseUrl.isBlank()) {
            return idpBaseUrl.replaceAll("/+$", "") + "/auth/me";
        }

        return DEFAULT_IDP_AUTH_ME_URL;
    }

    private AuthorizedUser resolveAuthorizedUser(RoutingContext ctx) {
        var authorization = ctx.request().getHeader("Authorization");
        if (authorization == null || !authorization.startsWith(TOKEN_TYPE_BEARER + " ")) {
            unauthorized(ctx, "Authorization header missing or invalid.");
            return null;
        }

        var token = authorization.substring(TOKEN_TYPE_BEARER.length()).trim();
        if (token.isBlank()) {
            unauthorized(ctx, "Authorization header missing or invalid.");
            return null;
        }

        var request = HttpRequest.newBuilder()
            .uri(URI.create(idpAuthMeUrl))
            .timeout(Duration.ofSeconds(3))
            .header("Authorization", TOKEN_TYPE_BEARER + " " + token)
            .GET()
            .build();

        try {
            var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                var body = new JsonObject(response.body());
                var idpUserId = body.getString("id");
                var username = body.getString("username");
                if (idpUserId == null || idpUserId.isBlank() || username == null || username.isBlank()) {
                    unauthorized(ctx, "Unable to resolve authorized user.");
                    return null;
                }
                return new AuthorizedUser(idpUserId.trim(), username.trim());
            }

            if (response.statusCode() == 401 || response.statusCode() == 403) {
                unauthorized(ctx, "Unauthorized");
                return null;
            }

            logger.warn("IDP /auth/me returned status {} with body {}", response.statusCode(), response.body());
            unauthorized(ctx, "Unable to verify access token.");
            return null;
        } catch (Exception ex) {
            logger.error("Failed to call IDP /auth/me endpoint", ex);
            unauthorized(ctx, "Authentication service unavailable.");
            return null;
        }
    }

    private void unauthorized(RoutingContext ctx, String message) {
        HttpResponseUtil.respondError(ctx, 401, message);
    }

    private record AuthorizedUser(String idpUserId, String username) {
    }
}
