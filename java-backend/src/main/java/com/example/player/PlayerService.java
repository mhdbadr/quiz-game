package com.example.player;

import com.example.player.dto.BindControllerRequest;
import com.example.player.model.ConnectionStatus;
import com.example.player.model.ControllerInfo;
import com.example.player.model.ControllerType;
import com.example.player.model.PlayerBinding;
import io.vertx.core.AsyncResult;
import io.vertx.core.Future;
import io.vertx.core.Handler;

import java.util.List;
import java.util.Optional;

public class PlayerService {

    private static final int MAX_ACTIVE_PLAYERS = 99;

    private final PlayerRepository playerRepository;

    public PlayerService() {
        this(new PlayerRepository());
    }

    public PlayerService(PlayerRepository playerRepository) {
        this.playerRepository = playerRepository;
    }

    public void registerController(String controllerId, String controllerTypeRaw,
                                   Handler<AsyncResult<ControllerInfo>> handler) {
        final String normalizedControllerId;
        final ControllerType controllerType;
        try {
            normalizedControllerId = requireNonBlank(controllerId, "controllerId is required");
            controllerType = ControllerType.from(controllerTypeRaw);
        } catch (IllegalArgumentException ex) {
            handler.handle(Future.failedFuture(new BadRequestException(ex.getMessage())));
            return;
        }

        playerRepository.upsertController(normalizedControllerId, controllerType, handler);
    }

    public void getAvailableControllers(Handler<AsyncResult<List<ControllerInfo>>> handler) {
        playerRepository.getAvailableControllers(handler);
    }

    public void bindController(BindControllerRequest request, Handler<AsyncResult<PlayerBinding>> handler) {
        if (request == null) {
            handler.handle(Future.failedFuture(new BadRequestException("Request body is required")));
            return;
        }

        final String userId;
        final String username;
        final String controllerId;
        final ControllerType requestedType;
        try {
            userId = requireNonBlank(request.getUserId(), "userId is required");
            username = requireNonBlank(request.getUsername(), "username is required");
            controllerId = requireNonBlank(request.getControllerId(), "controllerId is required");
            requestedType = ControllerType.from(request.getControllerType());
        } catch (IllegalArgumentException ex) {
            handler.handle(Future.failedFuture(new BadRequestException(ex.getMessage())));
            return;
        }

        playerRepository.getBindingByUserId(userId, existingBindingByUser -> {
            if (existingBindingByUser.failed()) {
                handler.handle(Future.failedFuture(existingBindingByUser.cause()));
                return;
            }
            if (existingBindingByUser.result().isPresent()) {
                handler.handle(Future.failedFuture(new ConflictException("User is already bound to a controller")));
                return;
            }

            playerRepository.getBoundPlayerCount(boundCount -> {
                if (boundCount.failed()) {
                    handler.handle(Future.failedFuture(boundCount.cause()));
                    return;
                }

                if (boundCount.result() >= MAX_ACTIVE_PLAYERS) {
                    handler.handle(Future.failedFuture(new CapacityExceededException("Maximum number of active players reached")));
                    return;
                }

                playerRepository.getControllerById(controllerId, controllerResult -> {
                    if (controllerResult.failed()) {
                        handler.handle(Future.failedFuture(controllerResult.cause()));
                        return;
                    }

                    Optional<ControllerInfo> optionalController = controllerResult.result();
                    if (optionalController.isEmpty()) {
                        handler.handle(Future.failedFuture(new NotFoundException("Controller not found")));
                        return;
                    }

                    ControllerInfo controller = optionalController.get();
                    if (controller.getControllerType() != requestedType) {
                        handler.handle(Future.failedFuture(new ConflictException("Controller type mismatch")));
                        return;
                    }

                    if (controller.getStatus() != ConnectionStatus.CONNECTED) {
                        handler.handle(Future.failedFuture(new ConflictException("Controller is disconnected")));
                        return;
                    }

                    playerRepository.getBindingByControllerId(controllerId, existingBindingByController -> {
                        if (existingBindingByController.failed()) {
                            handler.handle(Future.failedFuture(existingBindingByController.cause()));
                            return;
                        }
                        if (existingBindingByController.result().isPresent()) {
                            handler.handle(Future.failedFuture(new ConflictException("Controller is already bound")));
                            return;
                        }

                        request.setUserId(userId);
                        request.setUsername(username);
                        request.setControllerId(controllerId);
                        request.setControllerType(requestedType.name());

                        playerRepository.bindController(request, controller, bindResult -> {
                            if (bindResult.failed()) {
                                Throwable cause = bindResult.cause();
                                if (cause instanceof IllegalStateException) {
                                    handler.handle(Future.failedFuture(new ConflictException(cause.getMessage())));
                                    return;
                                }
                                handler.handle(Future.failedFuture(cause));
                                return;
                            }

                            handler.handle(Future.succeededFuture(bindResult.result()));
                        });
                    });
                });
            });
        });
    }

    public void getLobbyPlayers(Handler<AsyncResult<List<PlayerBinding>>> handler) {
        playerRepository.getAllBindings(handler);
    }

    public void unbindController(String userId, Handler<AsyncResult<Void>> handler) {
        final String normalizedUserId;
        try {
            normalizedUserId = requireNonBlank(userId, "userId is required");
        } catch (IllegalArgumentException ex) {
            handler.handle(Future.failedFuture(new BadRequestException(ex.getMessage())));
            return;
        }

        playerRepository.unbindByUserId(normalizedUserId, handler);
    }

    private String requireNonBlank(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
        return value.trim();
    }

    public static class BadRequestException extends RuntimeException {
        public BadRequestException(String message) {
            super(message);
        }
    }

    public static class NotFoundException extends RuntimeException {
        public NotFoundException(String message) {
            super(message);
        }
    }

    public static class ConflictException extends RuntimeException {
        public ConflictException(String message) {
            super(message);
        }
    }

    public static class CapacityExceededException extends RuntimeException {
        public CapacityExceededException(String message) {
            super(message);
        }
    }
}
