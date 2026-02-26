package com.example.player.model;

import java.time.Instant;

public class PlayerBinding {

    private final String userId;
    private final String username;
    private final String controllerId;
    private final ControllerType controllerType;
    private final Instant joinedAt;
    private boolean ready;
    private boolean connected;

    public PlayerBinding(
            String userId,
            String username,
            String controllerId,
            ControllerType controllerType,
            Instant joinedAt
    ) {
        this.userId = userId;
        this.username = username;
        this.controllerId = controllerId;
        this.controllerType = controllerType;
        this.joinedAt = joinedAt;
        this.ready = false;
        this.connected = true;
    }

    public String getUserId() {
        return userId;
    }

    public String getUsername() {
        return username;
    }

    public String getControllerId() {
        return controllerId;
    }

    public ControllerType getControllerType() {
        return controllerType;
    }

    public Instant getJoinedAt() {
        return joinedAt;
    }

    public boolean isReady() {
        return ready;
    }

    public void setReady(boolean ready) {
        this.ready = ready;
    }

    public boolean isConnected() {
        return connected;
    }

    public void setConnected(boolean connected) {
        this.connected = connected;
    }
}
