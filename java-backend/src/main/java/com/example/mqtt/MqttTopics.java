package com.example.mqtt;

// Utility class to manage MQTT topics for the quiz game.
public final class MqttTopics {

    // All topics should start with this prefix.
    public static final String PREFIX = System.getenv("MQTT_MESSAGE_PREFIX");

    private MqttTopics() { /* prevent instantiation */ }

    /**
     * Returns the MQTT prefix from the environment.
     */
    public static String getPrefix() {
        if (PREFIX == null || PREFIX.isBlank()) {
            return "group-20/"; // Default prefix for local development
        }
        return PREFIX.endsWith("/") ? PREFIX : PREFIX + "/";
    }

    // Wildcard topics for subscribing to all controllers or players.
    public static String controllerRegisterWildcard() {
        return getPrefix() + "controller/+/register";
    }

    // Wildcard topic for subscribing to all controller ping messages.
    public static String controllerPongWildcard() {
        return getPrefix() + "controller/+/pong";
    }

    public static String controllerDisconnectWildcard() {
        return getPrefix() + "controller/+/disconnect";
    }

    public static String controllerRfidWildcard() {
        return getPrefix() + "controller/+/rfid";
    }

    // Wildcard topic for subscribing to all player ready messages.
    public static String playerReadyWildcard() {
        return getPrefix() + "player/+/ready";
    }

    // Wildcard topic for subscribing to all player answer messages.
    public static String playerAnswerWildcard() {
        return getPrefix() + "player/+/answer";
    }

    /**
     * Builds the topic for controller registration.
     * @param controllerId
     * @return The MQTT topic for controller registration
     */
    public static String controllerRegister(String controllerId) {
        return getPrefix() + "controller/" + controllerId + "/register";
    }

    /**
     * Builds the topic for controller ping messages.
     * @param controllerId
     * @return The MQTT topic for controller ping messages
     */
    public static String controllerPing(String controllerId) {
        return getPrefix() + "controller/" + controllerId + "/ping";
    }

    /**
     * Builds the topic for controller pong messages.
     * @param controllerId
     * @return The MQTT topic for controller pong messages
     */
    public static String controllerPong(String controllerId) {
        return getPrefix() + "controller/" + controllerId + "/pong";
    }

    public static String controllerDisconnect(String controllerId) {
        return getPrefix() + "controller/" + controllerId + "/disconnect";
    }

    public static String controllerRfid(String controllerId) {
        return getPrefix() + "controller/" + controllerId + "/rfid";
    }

    public static String controllerMessage(String controllerId) {
        return getPrefix() + "controller/" + controllerId + "/message";
    }

    public static String controllerSession(String controllerId) {
        return getPrefix() + "controller/" + controllerId + "/session";
    }

    /**
     * Builds the topic for player registration.
     * @param playerId
     * @return The MQTT topic for player registration
     */
    public static String playerReady(String playerId) {
        return getPrefix() + "player/" + playerId + "/ready";
    }

    /**
     * Builds the topic for player status updates.
     * @param playerId
     * @return The MQTT topic for player status updates
     */
    public static String playerStatus(String playerId) {
        return getPrefix() + "player/" + playerId + "/status";
    }

    /**
     * Builds the topic for game state updates.
     * @return The MQTT topic for game state updates
     */
    public static String gameState() {
        return getPrefix() + "game/state";
    }

    /**
     * Builds the topic for game countdown updates.
     * @return The MQTT topic for game countdown updates
     */
    public static String gameCountdown() {
        return getPrefix() + "game/countdown";
    }

    /**
     * Builds the topic for game question updates.
     * @return The MQTT topic for game question updates
     */
    public static String gameQuestion() {
        return getPrefix() + "game/question";
    }

    /**
     * Builds the topic for player answer updates.
     * @param playerId
     * @return The MQTT topic for player answer updates
     */
    public static String playerAnswer(String playerId) {
        return getPrefix() + "player/" + playerId + "/answer";
    }

    /**
     * Builds the topic for player result updates.
     * @param playerId
     * @return The MQTT topic for player result updates
     */
    public static String playerResult(String playerId) {
        return getPrefix() + "player/" + playerId + "/result";
    }

    /**
     * Builds the topic for game end updates.
     * @return The MQTT topic for game end updates
     */
    public static String gameEnd() {
        return getPrefix() + "game/end";
    }
}
