package com.example.mqtt;

import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.eventbus.EventBus;
import io.vertx.core.json.JsonObject;
import io.vertx.mqtt.MqttClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.UUID;

// Class responsible for handling MQTT messages and translating them to EventBus messages
public class MqttController {

    private static final Logger logger = LoggerFactory.getLogger(MqttController.class);

    private final MqttService mqttService;
    private final MqttClient mqttClient;
    private final EventBus eventBus;

    public MqttController(MqttClient mqttClient, Vertx vertx) {
        this.mqttClient = mqttClient;
        this.mqttService = new MqttService(mqttClient);
        this.eventBus = vertx.eventBus();
    }

    public void registerEventBusConsumers() {
        // Listen for game state updates and publish them to MQTT clients
        this.eventBus.consumer("mqtt.game.state", msg -> {
            JsonObject body = asJson(msg.body()); // Convert the message body to a JsonObject
            if (body == null) return;

            // Extract relevant fields from the message body and publish the game state to MQTT clients
            mqttService.publishGameState(
                    body.getString("state", "LOBBY"),
                    body.getInteger("sessionId", 0),
                    body.getInteger("questionIndex", 0),
                    body.getInteger("totalQuestions", 0)
            );
        });

        // Listen for countdown updates and publish them to MQTT clients
        this.eventBus.consumer("mqtt.game.countdown", msg -> {
            JsonObject body = asJson(msg.body()); // Convert the message body to a JsonObject
            if (body == null) return;

            // Extract relevant fields from the message body and publish the countdown update to MQTT clients
            mqttService.publishCountdown(
                    body.getInteger("sessionId", 0),
                    body.getInteger("secondsLeft", 0)
            );
        });

        // Listen for new questions and publish them to MQTT clients
        this.eventBus.consumer("mqtt.game.question", msg -> {
            JsonObject body = asJson(msg.body()); // Convert the message body to a JsonObject
            if (body != null) {
                // Publish the question to MQTT clients using the MqttService
                mqttService.publishQuestion(body);
            }
        });

        // Listen for player status updates and publish them to MQTT clients
        this.eventBus.consumer("mqtt.player.status", msg -> {
            JsonObject body = asJson(msg.body());
            if (body == null) return;

            // Extract relevant fields from the message body and publish the player status update to MQTT
            mqttService.publishPlayerStatus(
                    body.getString("playerId"),
                    body.getString("username", ""),
                    body.getString("controllerId", ""),
                    body.getBoolean("ready", false),
                    body.getBoolean("disconnected", false),
                    body.getDouble("score", 0.0)
            );
        });

        // Listen for player result updates and publish them to MQTT clients
        this.eventBus.consumer("mqtt.player.result", msg -> {
            JsonObject body = asJson(msg.body());
            if (body == null) return;

            // Extract the playerId from the message body
            String playerId = body.getString("playerId");
            if (playerId == null || playerId.isBlank()) {
                logger.warn("mqtt.player.result is missing playerId");
                return;
            }

            // Publish the player result update to MQTT clients using the MqttService
            mqttService.publishPlayerResult(playerId, body);
        });

        // Listen for ping requests from controllers and publish ping messages to MQTT clients
        this.eventBus.consumer("mqtt.controller.ping", msg -> {
            JsonObject body = asJson(msg.body());
            if (body == null) return;

            mqttService.publishPing(
                    body.getString("controllerId"),
                    body.getString("requestId", UUID.randomUUID().toString()),
                    body.getString("kind", "heartbeat")
            );
        });

        // Listen for game end events and publish them to MQTT clients
        this.eventBus.consumer("mqtt.game.end", msg -> {
            JsonObject body = asJson(msg.body());
            if (body == null) return;

            mqttService.publishGameEnd(
                    body.getLong("sessionId", 0L),
                    body.getInteger("totalQuestions", 0)
            );
        });
    }

    // Listen MQTT messages from clients and translate them into EventBus messages
    public void registerMqttConsumers() {
        mqttClient.publishHandler(message -> {
            Buffer payload = message.payload(); // Get the payload of the MQTT message
            String topic = message.topicName(); // Get the topic of the MQTT message

            logger.info("Message received via MQTT. Topic: {}, Payload: {}", topic, payload);

            if (isControllerRegisterTopic(topic)) {
                logger.info("MQTT controller register topic detected: {}", topic);
            } else if (isControllerPongTopic(topic)) {
                logger.info("MQTT controller pong topic detected: {}", topic);
            } else if (isPlayerReadyTopic(topic)) {
                logger.info("MQTT player ready topic detected: {}", topic);
            } else if (isPlayerAnswerTopic(topic)) {
                logger.info("MQTT player answer topic detected: {}", topic);
            } else {
                logger.info("Handler for topic {} is not implemented", topic);
            }
        });

        // Subscribe to relevant MQTT topics with QoS levels
        mqttClient.subscribe(Map.of(
                MqttTopics.controllerRegisterWildcard(), 1,
                MqttTopics.controllerPongWildcard(), 0,
                MqttTopics.playerReadyWildcard(), 1,
                MqttTopics.playerAnswerWildcard(), 1
        ));
    }

    // Helper method to convert EventBus message body to JsonObject if possible
    private JsonObject asJson(Object body) {
        // If the body is already a JsonObject, return it directly
        if (body instanceof JsonObject jsonObject) {
            return jsonObject;
        }
        // If the body is a String, attempt to parse it as JSON
        if (body instanceof String stringBody) {
            try {
                return new JsonObject(stringBody);
            } catch (RuntimeException ex) {
                logger.warn("Invalid EventBus JSON payload: {}", ex.getMessage());
            }
        }
        return null;
    }

    // Identify if the topic matches the expected pattern for controller registration
    private boolean isControllerRegisterTopic(String topic) {
        return topic.startsWith(MqttTopics.getPrefix() + "controller/") && topic.endsWith("/register");
    }

    // Identify if the topic matches the expected pattern for controller pong responses
    private boolean isControllerPongTopic(String topic) {
        return topic.startsWith(MqttTopics.getPrefix() + "controller/") && topic.endsWith("/pong");
    }

    // Identify if the topic matches the expected pattern for player ready status updates
    private boolean isPlayerReadyTopic(String topic) {
        return topic.startsWith(MqttTopics.getPrefix() + "player/") && topic.endsWith("/ready");
    }

    // Identify if the topic matches the expected pattern for player answer submissions
    private boolean isPlayerAnswerTopic(String topic) {
        return topic.startsWith(MqttTopics.getPrefix() + "player/") && topic.endsWith("/answer");
    }
}
