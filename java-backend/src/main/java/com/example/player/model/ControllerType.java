package com.example.player.model;

import java.util.Locale;

public enum ControllerType {
    WEB,
    HARDWARE;

    public static ControllerType from(String rawValue) {
        if (rawValue == null || rawValue.isBlank()) {
            throw new IllegalArgumentException("controllerType is required");
        }

        try {
            return ControllerType.valueOf(rawValue.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("controllerType must be WEB or HARDWARE");
        }
    }
}
