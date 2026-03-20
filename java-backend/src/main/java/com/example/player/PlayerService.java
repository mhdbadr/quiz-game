package com.example.player;

import com.example.player.dto.BindControllerRequest;
import com.example.player.model.ConnectionStatus;
import com.example.player.model.ControllerInfo;
import com.example.player.model.ControllerType;
import com.example.player.model.PlayerBinding;
import io.vertx.core.AsyncResult;
import io.vertx.core.Future;
import io.vertx.core.Handler;

import java.time.Instant;
import java.util.ArrayList;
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

    // Mark the controller as connected when it sends a pong or reconnects.
    public void markControllerConnected(String controllerId) {
        var normalizedControllerId = requireNonBlank(controllerId, "controllerId is required");
        playerRepository.updateControllerStatus(normalizedControllerId, ConnectionStatus.CONNECTED, result -> {
        });
    }

    public void markControllerDisconnected(String controllerId) {
        var normalizedControllerId = requireNonBlank(controllerId, "controllerId is required");
        playerRepository.updateControllerStatus(normalizedControllerId, ConnectionStatus.DISCONNECTED, result -> {
        });
    }

    // Update the ready flag for the current player in the lobby.
    public boolean updatePlayerReady(String userId, boolean ready) {
        var normalizedUserId = requireNonBlank(userId, "userId is required");
        return playerRepository.updatePlayerReady(normalizedUserId, ready);
    }

    public Optional<PlayerBinding> updatePlayerReadyByControllerId(String controllerId, boolean ready) {
        var normalizedControllerId = requireNonBlank(controllerId, "controllerId is required");
        var binding = playerRepository.getBindingByControllerId(normalizedControllerId);
        binding.ifPresent(playerBinding -> playerRepository.updatePlayerReady(playerBinding.getUserId(), ready));
        return binding;
    }

    // Return all known controllers for MQTT heartbeat checks.
    public List<ControllerInfo> getAllControllers() {
        return playerRepository.getAllControllers();
    }

    // Return the player that is currently bound to one controller.
    public Optional<PlayerBinding> getBindingByControllerId(String controllerId) {
        var normalizedControllerId = requireNonBlank(controllerId, "controllerId is required");
        return playerRepository.getBindingByControllerId(normalizedControllerId);
    }

    // Disconnect controllers that have not answered in time.
    public List<ControllerInfo> disconnectControllersWithoutHeartbeat(long timeoutMs) {
        if (timeoutMs <= 0) {
            throw new BadRequestException("timeoutMs must be greater than zero");
        }

        return playerRepository.disconnectControllersWithoutHeartbeat(timeoutMs);
    }

    // Return only players whose controllers are still connected.
    public List<PlayerBinding> getActiveLobbyPlayers() {
        var allPlayers = playerRepository.getAllBindings();
        var activePlayers = new ArrayList<PlayerBinding>();

        for (var player : allPlayers) {
            if (player.isConnected()) {
                activePlayers.add(player);
            }
        }

        return activePlayers;
    }

    // Disconnect controllers that did not answer after the given ping time.
    public List<ControllerInfo> disconnectControllersWithoutPongSince(Instant pingSentAt) {
        if (pingSentAt == null) {
            throw new BadRequestException("pingSentAt is required");
        }

        return playerRepository.disconnectControllersWithoutPongSince(pingSentAt);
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
