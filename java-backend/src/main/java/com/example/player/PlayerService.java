package com.example.player;

import com.example.player.dto.BindControllerRequest;
import com.example.player.model.ConnectionStatus;
import com.example.player.model.ControllerInfo;
import com.example.player.model.ControllerType;
import com.example.player.model.PlayerBinding;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public class PlayerService {

    private static final int MAX_ACTIVE_PLAYERS = 99;

    private final PlayerRepository playerRepository;

    public PlayerService() {
        // Use the singleton instance of PlayerRepository for the service
        this(PlayerRepository.getInstance());
    }

    public PlayerService(PlayerRepository playerRepository) {
        this.playerRepository = playerRepository;
    }

    public ControllerInfo registerController(String controllerId, String controllerTypeRaw) {
        var normalizedControllerId = requireNonBlank(controllerId, "controllerId is required");
        var controllerType = ControllerType.from(controllerTypeRaw);

        return playerRepository.upsertController(normalizedControllerId, controllerType);
    }

    public List<ControllerInfo> getAvailableControllers() {
        return playerRepository.getAvailableControllers();
    }

    // Get all controllers regardless of their availability, sorted by controllerId
    public List<ControllerInfo> getAllControllers() {
        return playerRepository.getAllControllers();
    }

    // mark controller as connected when it connects to the server
    public void markControllerConnected(String controllerId) {
        var normalizedControllerId = requireNonBlank(controllerId, "controllerId is required");
        playerRepository.updateControllerStatus(normalizedControllerId, ConnectionStatus.CONNECTED);
    }

    // Update controller status to disconnected when it disconnects from the server
    public void updatePlayerReady(String userId, boolean ready) {
        var normalizedUserId = requireNonBlank(userId, "userId is required");
        playerRepository.updatePlayerReady(normalizedUserId, ready);
    }

    public PlayerBinding bindController(BindControllerRequest request) {
        if (request == null) {
            throw new BadRequestException("Request body is required");
        }

        var userId = requireNonBlank(request.getUserId(), "userId is required");
        var username = requireNonBlank(request.getUsername(), "username is required");
        var controllerId = requireNonBlank(request.getControllerId(), "controllerId is required");
        var requestedType = ControllerType.from(request.getControllerType());

        if (playerRepository.getBindingByUserId(userId).isPresent()) {
            throw new ConflictException("User is already bound to a controller");
        }

        if (playerRepository.getBoundPlayerCount() >= MAX_ACTIVE_PLAYERS) {
            throw new CapacityExceededException("Maximum number of active players reached");
        }

        var controller = playerRepository.getControllerById(controllerId)
            .orElseThrow(() -> new NotFoundException("Controller not found"));

        if (controller.getControllerType() != requestedType) {
            throw new ConflictException("Controller type mismatch");
        }

        if (controller.getStatus() != ConnectionStatus.CONNECTED) {
            throw new ConflictException("Controller is disconnected");
        }

        if (playerRepository.getBindingByControllerId(controllerId).isPresent()) {
            throw new ConflictException("Controller is already bound");
        }

        request.setUserId(userId);
        request.setUsername(username);
        request.setControllerId(controllerId);
        request.setControllerType(requestedType.name());

        return playerRepository.bindController(request, controller);
    }

    public List<PlayerBinding> getLobbyPlayers() {
        return playerRepository.getAllBindings();
    }

    // Return only players whose controllers are still connected.
    public List<PlayerBinding> getActiveLobbyPlayers() {
        // Filter the bindings to only include those whose controllers are still connected
        var allPlayers = playerRepository.getAllBindings();
        var activePlayers = new java.util.ArrayList<PlayerBinding>();

        for (var player : allPlayers) {
            if (player.isConnected()) {
                activePlayers.add(player);
            }
        }

        return activePlayers;
    }

    // Get the player binding by userId, return empty if not found
    public Optional<PlayerBinding> getBindingByControllerId(String controllerId) {
        var normalizedControllerId = requireNonBlank(controllerId, "controllerId is required");
        return playerRepository.getBindingByControllerId(normalizedControllerId);
    }

    // Disconnect controllers that have not answered for too long.
    public List<ControllerInfo> disconnectControllersWithoutHeartbeat(long timeoutMs) {
        if (timeoutMs <= 0) {
            throw new BadRequestException("timeoutMs must be greater than zero");
        }

        return playerRepository.disconnectControllersWithoutHeartbeat(timeoutMs);
    }

    // Disconnect controllers that did not answer after the given ping timestamp.
    public List<ControllerInfo> disconnectControllersWithoutPongSince(Instant pingSentAt) {
        if (pingSentAt == null) {
            throw new BadRequestException("pingSentAt is required");
        }

        // If the pingSentAt is in the future, it means the timestamp is invalid and we should not disconnect any controllers.
        return playerRepository.disconnectControllersWithoutPongSince(pingSentAt);
    }

    public void unbindController(String userId) {
        var normalizedUserId = requireNonBlank(userId, "userId is required");
        playerRepository.unbindByUserId(normalizedUserId);
    }

    private String requireNonBlank(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException(message);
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
