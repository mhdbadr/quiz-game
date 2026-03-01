package com.example.player;

import com.example.http.HttpController;
import com.example.player.dto.BindControllerRequest;
import com.example.player.model.ControllerInfo;
import com.example.player.model.PlayerBinding;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class PlayerController implements HttpController {

    private static final Logger logger = LoggerFactory.getLogger(PlayerController.class);

    private final PlayerService playerService;

    public PlayerController(Vertx vertx) {
        this.playerService = new PlayerService();
    }

    @Override
    public void registerRoutes(Router router) {
        router.post("/api/controllers/register").handler(this::handleRegisterController);
        router.get("/api/controllers/available").handler(this::handleGetAvailableControllers);
        router.post("/api/players/bind").handler(this::handleBindController);
        router.delete("/api/players/bind/:userId").handler(this::handleUnbindController);
        router.get("/api/lobby/status").handler(this::handleLobbyStatus);
    }

    private void handleRegisterController(RoutingContext ctx) {
        try {
            var body = ctx.body().asJsonObject();
            if (body == null) {
                throw new PlayerService.BadRequestException("Request body is required");
            }

            var controller = playerService.registerController(
                body.getString("controllerId"),
                body.getString("controllerType")
            );

            ctx.response()
                .setStatusCode(201)
                .putHeader("content-type", "application/json")
                .end(toControllerJson(controller).encode());
        } catch (RuntimeException ex) {
            handleError(ctx, ex);
        }
    }

    private void handleGetAvailableControllers(RoutingContext ctx) {
        try {
            var controllers = playerService.getAvailableControllers();
            var payload = new JsonArray();
            for (var controller : controllers) {
                payload.add(toControllerJson(controller));
            }

            ctx.response()
                .setStatusCode(200)
                .putHeader("content-type", "application/json")
                .end(payload.encode());
        } catch (RuntimeException ex) {
            handleError(ctx, ex);
        }
    }

    private void handleBindController(RoutingContext ctx) {
        try {
            var body = ctx.body().asJsonObject();
            if (body == null) {
                throw new PlayerService.BadRequestException("Request body is required");
            }

            var request = new BindControllerRequest();
            request.setUserId(body.getString("userId"));
            request.setUsername(body.getString("username"));
            request.setControllerId(body.getString("controllerId"));
            request.setControllerType(body.getString("controllerType"));

            var binding = playerService.bindController(request);

            ctx.response()
                .setStatusCode(200)
                .putHeader("content-type", "application/json")
                .end(toBindingJson(binding).encode());
        } catch (RuntimeException ex) {
            handleError(ctx, ex);
        }
    }

    private void handleUnbindController(RoutingContext ctx) {
        try {
            var userId = ctx.pathParam("userId");
            playerService.unbindController(userId);

            ctx.response()
                .setStatusCode(204)
                .end();
        } catch (RuntimeException ex) {
            handleError(ctx, ex);
        }
    }

    private void handleLobbyStatus(RoutingContext ctx) {
        try {
            var players = playerService.getLobbyPlayers();
            var payload = new JsonArray();
            for (var player : players) {
                payload.add(toBindingJson(player));
            }

            ctx.response()
                .setStatusCode(200)
                .putHeader("content-type", "application/json")
                .end(new JsonObject().put("players", payload).encode());
        } catch (RuntimeException ex) {
            handleError(ctx, ex);
        }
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

    private void handleError(RoutingContext ctx, RuntimeException ex) {
        int statusCode;
        if (ex instanceof PlayerService.BadRequestException) {
            statusCode = 400;
        } else if (ex instanceof PlayerService.NotFoundException) {
            statusCode = 404;
        } else if (ex instanceof PlayerService.ConflictException) {
            statusCode = 409;
        } else if (ex instanceof PlayerService.CapacityExceededException) {
            statusCode = 429;
        } else {
            statusCode = 500;
            logger.error("Player controller failed", ex);
        }

        ctx.response()
            .setStatusCode(statusCode)
            .putHeader("content-type", "application/json")
            .end(new JsonObject().put("message", ex.getMessage()).encode());
    }
}
