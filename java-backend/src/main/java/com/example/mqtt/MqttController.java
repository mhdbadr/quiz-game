package com.example.mqtt;

import com.example.player.PlayerService;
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
    private final PlayerService playerService;

    public MqttController(MqttClient mqttClient, Vertx vertx) {
        this.mqttClient = mqttClient;
        this.mqttService = new MqttService(mqttClient);
        this.eventBus = vertx.eventBus();
        this.playerService = new PlayerService();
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
                handleControllerRegister(topic, payload);
            } else if (isControllerPongTopic(topic)) {
                handleControllerPong(topic);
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

    // Handle controller registration messages received via MQTT
    private void handleControllerRegister(String topic, Buffer payload) {
        // Extract the ControllerId from the MQTT topic
        String controllerId = getControllerIdFromTopic(topic);
        if (controllerId == null || controllerId.isBlank()) {
            logger.warn("Controller-ID konnte nicht aus dem Topic gelesen werden: {}", topic);
            return;
        }

        // parse the MQTT payload as a JsonObject
        JsonObject body = parsePayload(payload);
        if (body == null) {
            logger.warn("Ungueltiges JSON beim Register fuer Controller {}", controllerId);
            return;
        }

        // Extract the controllerType from the JSON payload
        String controllerType = body.getString("controllerType");
        if (controllerType == null || controllerType.isBlank()) {
            logger.warn("controllerType fehlt fuer Controller {}", controllerId);
            return;
        }

        try {
            // Register the controller using the PlayerService and log the registration details
            var controller = playerService.registerController(controllerId, controllerType);
            logger.info("Controller registriert: id={}, type={}, status={}",
                    controller.getControllerId(),
                    controller.getControllerType(),
                    controller.getStatus());
        } catch (RuntimeException ex) {
            logger.warn("Controller {} konnte nicht registriert werden: {}", controllerId, ex.getMessage());
        }
    }

    // Handle controller pong messages received via MQTT
    private void handleControllerPong(String topic) {
        // Extract the ControllerId from the MQTT pong topic
        String controllerId = getControllerIdFromPongTopic(topic);
        if (controllerId == null || controllerId.isBlank()) {
            logger.warn("Controller-ID konnte nicht aus dem Pong-Topic gelesen werden: {}", topic);
            return;
        }

        try {
            // Pong means the controller is still connected
            playerService.markControllerConnected(controllerId);
            logger.info("Controller per pong bestaetigt: {}", controllerId);
        } catch (RuntimeException ex) {
            logger.warn("Pong fuer Controller {} konnte nicht verarbeitet werden: {}", controllerId, ex.getMessage());
        }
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

    // Helper method to parse MQTT payload as JsonObject, with error handling
    private JsonObject parsePayload(Buffer payload) {
        if (payload == null || payload.length() == 0) return new JsonObject();

        try {
            return payload.toJsonObject();
        } catch (RuntimeException ex) {
            logger.warn("Invalid MQTT JSON payload: {}", ex.getMessage());
            return null;
        }
    }

    // Extract ControllerId from the MQTT topic
    private String getControllerIdFromTopic(String topic) {
        String prefix = MqttTopics.getPrefix() + "controller/";
        if (topic == null || !topic.startsWith(prefix) || !topic.endsWith("/register")) {
            return null;
        }

        String rest = topic.substring(prefix.length()); // Remove the prefix to get "<controllerId>/register"
        String[] parts = rest.split("/"); // Split the remaining string by "/" to separate the controllerId from "register"
        if (parts.length < 2) return null;

        return parts[0]; // return the ControllerId
    }

    // Extract ControllerId from the MQTT pong topic
    private String getControllerIdFromPongTopic(String topic) {
        String prefix = MqttTopics.getPrefix() + "controller/";
        if (topic == null || !topic.startsWith(prefix) || !topic.endsWith("/pong")) {
            return null;
        }

        String rest = topic.substring(prefix.length());
        String[] parts = rest.split("/");
        if (parts.length < 2) return null;

        return parts[0];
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
