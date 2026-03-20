package com.example.player;

import com.example.http.HttpController;
import com.example.player.dto.BindControllerRequest;
import com.example.player.model.ControllerInfo;
import com.example.player.model.PlayerBinding;
import io.vertx.core.Vertx;
import io.vertx.core.eventbus.EventBus;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

public class PlayerController implements HttpController {

    private static final Logger logger = LoggerFactory.getLogger(PlayerController.class);
    private static final String TOKEN_TYPE_BEARER = "Bearer";
    private static final String DEFAULT_IDP_AUTH_ME_URL = "http://idp:8080/api/v1/auth/me";

    private final PlayerService playerService;
    private final HttpClient httpClient;
    private final String idpAuthMeUrl;
    private final EventBus eventBus;

    public PlayerController(Vertx vertx) {
        this.playerService = new PlayerService();
        this.httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();
        this.idpAuthMeUrl = resolveIdpAuthMeUrl();
        this.eventBus = vertx.eventBus();
    }

    @Override
    public void registerRoutes(Router router) {
        router.post("/api/controllers/register").handler(this::handleRegisterController);
        router.get("/api/controllers/available").handler(this::handleGetAvailableControllers);
        router.post("/api/players/bind").handler(this::handleBindController);
        router.delete("/api/players/bind/me").handler(this::handleUnbindOwnController);
        router.delete("/api/players/bind/:userId").handler(this::handleUnbindController);
        router.get("/api/lobby/status").handler(this::handleLobbyStatus);
    }

    private void handleRegisterController(RoutingContext ctx) {
        try {
            var body = ctx.body().asJsonObject();
            if (body == null) {
                throw new PlayerService.BadRequestException("Request body is required");
            }

            playerService.registerController(
                body.getString("controllerId"),
                body.getString("controllerType"),
                result -> {
                    if (result.failed()) {
                        handleError(ctx, result.cause());
                        return;
                    }

                    ctx.response()
                        .setStatusCode(201)
                        .putHeader("content-type", "application/json")
                        .end(toControllerJson(result.result()).encode());
                }
            );

        } catch (Throwable ex) {
            handleError(ctx, ex);
        }
    }

    private void handleGetAvailableControllers(RoutingContext ctx) {
        playerService.getAvailableControllers(result -> {
            if (result.failed()) {
                handleError(ctx, result.cause());
                return;
            }

            var payload = new JsonArray();
            for (var controller : result.result()) {
                payload.add(toControllerJson(controller));
            }

            ctx.response()
                .setStatusCode(200)
                .putHeader("content-type", "application/json")
                .end(payload.encode());
        });
    }

    private void handleBindController(RoutingContext ctx) {
        try {
            var authorizedUser = resolveAuthorizedUser(ctx);
            if (authorizedUser == null) {
                return;
            }

            var body = ctx.body().asJsonObject();
            if (body == null) {
                throw new PlayerService.BadRequestException("Request body is required");
            }

            var request = new BindControllerRequest();
            request.setUserId(authorizedUser.userId());
            request.setUsername(authorizedUser.username());
            request.setControllerId(body.getString("controllerId"));
            request.setControllerType(body.getString("controllerType"));

            playerService.bindController(request, result -> {
                if (result.failed()) {
                    handleError(ctx, result.cause());
                    return;
                }

                var binding = result.result();
                // Publish player status to MQTT topic for lobby updates
                eventBus.publish("mqtt.player.status", new JsonObject()
                    .put("playerId", binding.getUserId())
                    .put("username", binding.getUsername())
                    .put("controllerId", binding.getControllerId())
                    .put("ready", binding.isReady())
                    .put("disconnected", !binding.isConnected())
                    .put("score", 0.0));

                ctx.response()
                    .setStatusCode(200)
                    .putHeader("content-type", "application/json")
                    .end(toBindingJson(binding).encode());
            });
        } catch (Throwable ex) {
            handleError(ctx, ex);
        }
    }

    private void handleUnbindController(RoutingContext ctx) {
        try {
            var authorizedUser = resolveAuthorizedUser(ctx);
            if (authorizedUser == null) {
                return;
            }

            var userId = ctx.pathParam("userId");
            if (userId == null || userId.isBlank()) {
                throw new PlayerService.BadRequestException("userId is required");
            }

            var normalizedUserId = userId.trim();
            if (!authorizedUser.userId().equals(normalizedUserId)) {
                forbidden(ctx, "You can only unbind your own controller.");
                return;
            }

            unbindAuthorizedUser(ctx, authorizedUser);
        } catch (Throwable ex) {
            handleError(ctx, ex);
        }
    }

    private void handleUnbindOwnController(RoutingContext ctx) {
        try {
            var authorizedUser = resolveAuthorizedUser(ctx);
            if (authorizedUser == null) {
                return;
            }

            unbindAuthorizedUser(ctx, authorizedUser);
        } catch (Throwable ex) {
            handleError(ctx, ex);
        }
    }

    private void unbindAuthorizedUser(RoutingContext ctx, AuthorizedUser authorizedUser) {
        playerService.unbindController(authorizedUser.userId(), result -> {
            if (result.failed()) {
                handleError(ctx, result.cause());
                return;
            }

            ctx.response()
                .setStatusCode(204)
                .end();
        });
    }

    private void handleLobbyStatus(RoutingContext ctx) {
        playerService.getLobbyPlayers(result -> {
            if (result.failed()) {
                handleError(ctx, result.cause());
                return;
            }

            var payload = new JsonArray();
            for (var player : result.result()) {
                payload.add(toBindingJson(player));
            }

            ctx.response()
                .setStatusCode(200)
                .putHeader("content-type", "application/json")
                .end(new JsonObject().put("players", payload).encode());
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
                var userId = body.getString("id");
                var username = body.getString("username");

                if (userId == null || userId.isBlank() || username == null || username.isBlank()) {
                    logger.warn("IDP /auth/me response missing required fields: {}", response.body());
                    unauthorized(ctx, "Unable to resolve authorized user.");
                    return null;
                }

                return new AuthorizedUser(userId.trim(), username.trim());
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
        if (ctx.response().ended()) {
            return;
        }

        ctx.response()
            .setStatusCode(401)
            .putHeader("content-type", "application/json")
            .end(new JsonObject().put("message", message).encode());
    }

    private void forbidden(RoutingContext ctx, String message) {
        if (ctx.response().ended()) {
            return;
        }

        ctx.response()
            .setStatusCode(403)
            .putHeader("content-type", "application/json")
            .end(new JsonObject().put("message", message).encode());
    }

    private record AuthorizedUser(String userId, String username) {
    }

    private JsonObject toControllerJson(ControllerInfo controller) {
        return new JsonObject()
            .put("controllerId", controller.getControllerId())
            .put("controllerType", controller.getControllerType().name())
            .put("status", controller.getStatus().name())
            .put("boundUserId", controller.getBoundUserId())
            .put("lastHeartbeatAt", controller.getLastHeartbeatAt().toString());
    }

    private JsonObject toBindingJson(PlayerBinding binding) {
        return new JsonObject()
            .put("userId", binding.getUserId())
            .put("username", binding.getUsername())
            .put("controllerId", binding.getControllerId())
            .put("controllerType", binding.getControllerType().name())
            .put("ready", binding.isReady())
            .put("connected", binding.isConnected())
            .put("joinedAt", binding.getJoinedAt().toString());
    }

    private void handleError(RoutingContext ctx, Throwable ex) {
        if (ctx.response().ended()) {
            return;
        }

        int statusCode;
        String message;
        if (ex instanceof PlayerService.BadRequestException) {
            statusCode = 400;
            message = ex.getMessage();
        } else if (ex instanceof PlayerService.NotFoundException) {
            statusCode = 404;
            message = ex.getMessage();
        } else if (ex instanceof PlayerService.ConflictException) {
            statusCode = 409;
            message = ex.getMessage();
        } else if (ex instanceof PlayerService.CapacityExceededException) {
            statusCode = 429;
            message = ex.getMessage();
        } else {
            statusCode = 500;
            message = "Internal server error";
            logger.error("Player controller failed", ex);
        }

        ctx.response()
            .setStatusCode(statusCode)
            .putHeader("content-type", "application/json")
            .end(new JsonObject().put("message", message).encode());
    }
}
