package com.example.player.model;

import java.time.Instant;

public class ControllerInfo {

    private final String controllerId;
    private final ControllerType controllerType;
    private ConnectionStatus status;
    private String boundUserId;
    private Instant lastHeartbeatAt;

    public ControllerInfo(String controllerId, ControllerType controllerType) {
        this.controllerId = controllerId;
        this.controllerType = controllerType;
        this.status = ConnectionStatus.CONNECTED;
        this.lastHeartbeatAt = Instant.now();
    }

    public String getControllerId() {
        return controllerId;
    }

    public ControllerType getControllerType() {
        return controllerType;
    }

    public ConnectionStatus getStatus() {
        return status;
    }

    public String getBoundUserId() {
        return boundUserId;
    }

    public Instant getLastHeartbeatAt() {
        return lastHeartbeatAt;
    }

    public boolean isAvailable() {
        return status == ConnectionStatus.CONNECTED && (boundUserId == null || boundUserId.isBlank());
    }

    public void bindToUser(String userId) {
        this.boundUserId = userId;
    }

    public void unbind() {
        this.boundUserId = null;
    }

    public void markConnected() {
        this.status = ConnectionStatus.CONNECTED;
        this.lastHeartbeatAt = Instant.now();
    }

    public void markDisconnected() {
        this.status = ConnectionStatus.DISCONNECTED;
    }
}
