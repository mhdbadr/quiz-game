package com.example.player;

import com.example.player.dto.BindControllerRequest;
import com.example.player.model.ConnectionStatus;
import com.example.player.model.ControllerInfo;
import com.example.player.model.ControllerType;
import com.example.player.model.PlayerBinding;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class PlayerRepository {

    // Eine gemeinsame Repository-Instanz fuer das ganze Backend.
    private static final PlayerRepository INSTANCE = new PlayerRepository();

    private final Map<String, ControllerInfo> controllersById = new ConcurrentHashMap<>();
    private final Map<String, PlayerBinding> bindingsByUserId = new ConcurrentHashMap<>();
    private final Map<String, String> userIdByControllerId = new ConcurrentHashMap<>();

    // Private Konstruktor, damit keine weiteren Instanzen erstellt werden koennen
    public static PlayerRepository getInstance() {
        return INSTANCE;
    }

    public ControllerInfo upsertController(String controllerId, ControllerType controllerType) {
        return controllersById.compute(controllerId, (id, existing) -> {
            if (existing == null) {
                return new ControllerInfo(controllerId, controllerType);
            }
            existing.markConnected();
            return existing;
        });
    }

    public Optional<ControllerInfo> getControllerById(String controllerId) {
        return Optional.ofNullable(controllersById.get(controllerId));
    }

    public List<ControllerInfo> getAvailableControllers() {
        var controllers = new ArrayList<ControllerInfo>();
        for (var controller : controllersById.values()) {
            if (controller.isAvailable()) {
                controllers.add(controller);
            }
        }
        controllers.sort(Comparator.comparing(ControllerInfo::getControllerId));
        return controllers;
    }

    // get all controllers regardless of their availability, sorted by controllerId
    public List<ControllerInfo> getAllControllers() {
        var controllers = new ArrayList<>(controllersById.values());
        controllers.sort(Comparator.comparing(ControllerInfo::getControllerId));
        return controllers;
    }

    public Optional<PlayerBinding> getBindingByUserId(String userId) {
        return Optional.ofNullable(bindingsByUserId.get(userId));
    }

    public Optional<PlayerBinding> getBindingByControllerId(String controllerId) {
        var userId = userIdByControllerId.get(controllerId);
        if (userId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(bindingsByUserId.get(userId));
    }

    public List<PlayerBinding> getAllBindings() {
        var bindings = new ArrayList<>(bindingsByUserId.values());
        bindings.sort(Comparator.comparing(PlayerBinding::getJoinedAt));
        return bindings;
    }

    public int getBoundPlayerCount() {
        return bindingsByUserId.size();
    }

    public synchronized PlayerBinding bindController(BindControllerRequest request, ControllerInfo controller) {
        var binding = new PlayerBinding(
            request.getUserId(),
            request.getUsername(),
            controller.getControllerId(),
            controller.getControllerType(),
            Instant.now()
        );

        bindingsByUserId.put(request.getUserId(), binding);
        userIdByControllerId.put(controller.getControllerId(), request.getUserId());
        controller.bindToUser(request.getUserId());
        controller.markConnected();

        return binding;
    }

    public synchronized void unbindByUserId(String userId) {
        var binding = bindingsByUserId.remove(userId);
        if (binding == null) {
            return;
        }

        userIdByControllerId.remove(binding.getControllerId());
        var controller = controllersById.get(binding.getControllerId());
        if (controller != null) {
            controller.unbind();
        }
    }

    public void updateControllerStatus(String controllerId, ConnectionStatus status) {
        var controller = controllersById.get(controllerId);
        if (controller == null) {
            return;
        }

        if (status == ConnectionStatus.CONNECTED) {
            controller.markConnected();
            var binding = getBindingByControllerId(controllerId).orElse(null);
            if (binding != null) {
                binding.setConnected(true);
            }
            return;
        }

        controller.markDisconnected();
        var binding = getBindingByControllerId(controllerId).orElse(null);
        if (binding != null) {
            binding.setConnected(false);
        }
    }

    // Mark controllers as disconnected when no pong arrived within the timeout.
    public List<ControllerInfo> disconnectControllersWithoutHeartbeat(long timeoutMs) {
        var disconnectedControllers = new ArrayList<ControllerInfo>();
        Instant cutoff = Instant.now().minusMillis(timeoutMs);

        for (var controller : controllersById.values()) {
            if (controller.getStatus() != ConnectionStatus.CONNECTED) {
                continue;
            }

            if (controller.getLastHeartbeatAt().isAfter(cutoff)) {
                continue;
            }

            controller.markDisconnected();
            var binding = getBindingByControllerId(controller.getControllerId()).orElse(null);
            if (binding != null) {
                binding.setConnected(false);
            }

            disconnectedControllers.add(controller);
        }

        disconnectedControllers.sort(Comparator.comparing(ControllerInfo::getControllerId));
        return disconnectedControllers;
    }

    // Mark controllers as disconnected when they did not answer after a specific ping was sent.
    public List<ControllerInfo> disconnectControllersWithoutPongSince(Instant pingSentAt) {
        var disconnectedControllers = new ArrayList<ControllerInfo>();

        for (var controller : controllersById.values()) {
            // Only consider controllers that are still marked as connected
            if (controller.getStatus() != ConnectionStatus.CONNECTED) {
                continue;
            }

            // If the last heartbeat is after the ping was sent, it means the controller answered and is still alive.
            if (controller.getLastHeartbeatAt().isAfter(pingSentAt)) {
                continue;
            }

            controller.markDisconnected(); // Mark the controller as disconnected if it did not answer after the ping was sent
            var binding = getBindingByControllerId(controller.getControllerId()).orElse(null);
            if (binding != null) {
                binding.setConnected(false);
            }

            disconnectedControllers.add(controller);
        }

        // Sort the disconnected controllers by their controllerId before returning
        disconnectedControllers.sort(Comparator.comparing(ControllerInfo::getControllerId));
        return disconnectedControllers;
    }

    // update player ready status when they toggle ready/unready in the lobby
    public void updatePlayerReady(String userId, boolean ready) {
        var binding = bindingsByUserId.get(userId); // get the binding for the user
        if (binding == null) return;

        binding.setReady(ready); // update the ready status in the binding
    }
}
