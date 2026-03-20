package com.example.mqtt;

import io.netty.handler.codec.mqtt.MqttQoS;
import io.vertx.core.json.JsonObject;
import io.vertx.mqtt.MqttClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Service class to handle all MQTT publishing logic for the quiz game.
public class MqttService {

    private static final Logger logger = LoggerFactory.getLogger(MqttService.class);

    private final MqttClient mqttClient;

    public MqttService(MqttClient mqttClient) {
        this.mqttClient = mqttClient;
    }

    // Send the current game state to all active controllers
    public void publishGameState(String state, int sessionId, int questionIndex, int totalQuestions) {
        JsonObject data = new JsonObject()
                .put("state", state)
                .put("sessionId", sessionId)
                .put("questionIndex", questionIndex)
                .put("totalQuestions", totalQuestions)
                .put("ts", System.currentTimeMillis());

        // Publish the current game state JSON to the game/state topic.
        mqttClient.publish(MqttTopics.gameState(), data.toBuffer(), MqttQoS.AT_MOST_ONCE, false, false);
        logger.info("MQTT published game state: {}", data);
    }

    // Send the countdown before the game starts.
    public void publishCountdown(int sessionId, int secondsLeft) {
        JsonObject data = new JsonObject()
                .put("sessionId", sessionId)
                .put("secondsLeft", secondsLeft)
                .put("ts", System.currentTimeMillis());

        // Publish the countdown JSON to the game/countdown topic.
        mqttClient.publish(MqttTopics.gameCountdown(), data.toBuffer(), MqttQoS.AT_MOST_ONCE, false, false);
        logger.info("MQTT published countdown: {}", data);
    }

    // Send one question to all active controllers.
    public void publishQuestion(JsonObject question) {
        // Publish the question JSON to the game/question topic.
        mqttClient.publish(MqttTopics.gameQuestion(), question.toBuffer(), MqttQoS.AT_MOST_ONCE, false, false);
        logger.info("MQTT published question: {}", question);
    }

    // Send the current player status to one player topic.
    public void publishPlayerStatus(String playerId, String username, String controllerId, boolean ready,
                                    boolean disconnected, double score) {
        JsonObject data = new JsonObject()
                .put("playerId", playerId)
                .put("username", username)
                .put("controllerId", controllerId)
                .put("ready", ready)
                .put("disconnected", disconnected)
                .put("score", score);

        // Publish the player status JSON to the player/{playerId}/status topic.
        mqttClient.publish(MqttTopics.playerStatus(playerId), data.toBuffer(), MqttQoS.AT_MOST_ONCE, false, false);
        logger.info("MQTT published player status: {}", data);
    }

    // Send the evaluated result for one player.
    public void publishPlayerResult(String playerId, JsonObject result) {
        // Publish the player result JSON to the player/{playerId}/result topic.
        mqttClient.publish(MqttTopics.playerResult(playerId), result.toBuffer(), MqttQoS.AT_MOST_ONCE, false, false);
        logger.info("MQTT published player result: {}", result);
    }

    // Send a ping to one controller for heartbeat checks.
    public void publishPing(String controllerId, String requestId, String kind) {
        JsonObject data = new JsonObject()
                .put("requestId", requestId)
                .put("kind", kind) // typ of ping: heartbeat or gameStateCheck
                .put("ts", System.currentTimeMillis());

        // Publish the ping JSON to the controller/{controllerId}/pong topic.
        mqttClient.publish(MqttTopics.controllerPing(controllerId), data.toBuffer(), MqttQoS.AT_MOST_ONCE, false, false);
        logger.info("MQTT published ping: {}", data);
    }

    // Send the final end event after the round is finished.
    public void publishGameEnd(long sessionId, int totalQuestions) {
        JsonObject data = new JsonObject()
                .put("sessionId", sessionId)
                .put("totalQuestions", totalQuestions)
                .put("finishedAt", System.currentTimeMillis());

        // Publish the game end JSON to the game/end topic.
        mqttClient.publish(MqttTopics.gameEnd(), data.toBuffer(), MqttQoS.AT_MOST_ONCE, false, false);
        logger.info("MQTT published game end: {}", data);
    }

    public void publishControllerMessage(String controllerId, String level, String message) {
        if (controllerId == null || controllerId.isBlank()) {
            return;
        }

        JsonObject data = new JsonObject()
                .put("controllerId", controllerId)
                .put("level", level == null || level.isBlank() ? "info" : level)
                .put("message", message == null ? "" : message)
                .put("ts", System.currentTimeMillis());

        mqttClient.publish(MqttTopics.controllerMessage(controllerId), data.toBuffer(), MqttQoS.AT_MOST_ONCE, false, false);
        logger.info("MQTT published controller message: {}", data);
    }

    public void publishControllerSession(String controllerId, String playerId, String username) {
        if (controllerId == null || controllerId.isBlank()) {
            return;
        }

        JsonObject data = new JsonObject()
                .put("controllerId", controllerId)
                .put("playerId", playerId == null ? "" : playerId)
                .put("username", username == null ? "" : username)
                .put("ts", System.currentTimeMillis());

        mqttClient.publish(MqttTopics.controllerSession(controllerId), data.toBuffer(), MqttQoS.AT_MOST_ONCE, false, false);
        logger.info("MQTT published controller session: {}", data);
    }
}
