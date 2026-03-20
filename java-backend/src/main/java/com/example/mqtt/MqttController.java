package com.example.mqtt;

import com.example.game.GameService;
import com.example.game.GameStateManager;
import com.example.lobby.LobbyDbService;
import com.example.player.PlayerService;
import com.example.player.dto.BindControllerRequest;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.eventbus.EventBus;
import io.vertx.core.json.JsonObject;
import io.vertx.mqtt.MqttClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

// Class responsible for handling MQTT messages and translating them to EventBus messages
public class MqttController {

    private static final Logger logger = LoggerFactory.getLogger(MqttController.class);
    private static final String TOKEN_TYPE_BEARER = "Bearer";
    private static final String DEFAULT_IDP_RFID_URL = "http://idp:8080/api/v1/auth/rfid";
    private static final String DEFAULT_IDP_AUTH_ME_URL = "http://idp:8080/api/v1/auth/me";

    private final MqttService mqttService;
    private final MqttClient mqttClient;
    private final EventBus eventBus;
    private final Vertx vertx;
    private final PlayerService playerService;
    private final GameService gameService;
    private final GameStateManager gameStateManager;
    private final LobbyDbService lobbyDbService;
    private final HttpClient httpClient;
    private final String idpRfidUrl;
    private final String idpAuthMeUrl;

    public MqttController(MqttClient mqttClient, Vertx vertx) {
        this.mqttClient = mqttClient;
        this.mqttService = new MqttService(mqttClient);
        this.vertx = vertx;
        this.eventBus = vertx.eventBus();
        this.playerService = new PlayerService();
        this.gameService = new GameService();
        this.gameStateManager = GameStateManager.getInstance(vertx);
        this.lobbyDbService = new LobbyDbService(vertx);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .build();
        this.idpRfidUrl = resolveUrl("IDP_RFID_LOGIN_URL", DEFAULT_IDP_RFID_URL);
        this.idpAuthMeUrl = resolveUrl("IDP_AUTH_ME_URL", DEFAULT_IDP_AUTH_ME_URL);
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
            } else if (isControllerDisconnectTopic(topic)) {
                handleControllerDisconnect(topic);
            } else if (isControllerRfidTopic(topic)) {
                handleControllerRfid(topic, payload);
            } else if (isControllerPongTopic(topic)) {
                handleControllerPong(topic);
            } else if (isPlayerReadyTopic(topic)) {
                handlePlayerReady(topic, payload);
            } else if (isPlayerAnswerTopic(topic)) {
                handlePlayerAnswer(topic, payload);
            } else {
                logger.info("Handler for topic {} is not implemented", topic);
            }
        });

        // Subscribe to relevant MQTT topics with QoS levels
        mqttClient.subscribe(Map.of(
                MqttTopics.controllerRegisterWildcard(), 1,
                MqttTopics.controllerDisconnectWildcard(), 1,
                MqttTopics.controllerRfidWildcard(), 1,
                MqttTopics.controllerPongWildcard(), 0,
                MqttTopics.playerReadyWildcard(), 1,
                MqttTopics.playerAnswerWildcard(), 1
        ));
    }

    // Handle controller registration messages received via MQTT
    private void handleControllerRegister(String topic, Buffer payload) {
        // Extract the ControllerId from the MQTT topic
        String controllerId = getIdFromTopic(topic, "controller", "register");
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

        // Register the controller in the PlayerService and log the result
        playerService.registerController(controllerId, controllerType, result -> {
            if (result.failed()) {
                logger.warn("Controller {} konnte nicht registriert werden: {}", controllerId, result.cause().getMessage());
                return;
            }

            var controller = result.result();
            logger.info("Controller registriert: id={}, type={}, status={}",
                    controller.getControllerId(),
                    controller.getControllerType(),
                    controller.getStatus());

            // After registering the controller, publish the status of the bound player to MQTT clients
            playerService.getBindingByControllerId(controllerId).ifPresent(binding ->
                    eventBus.publish("mqtt.player.status", new JsonObject()
                            .put("playerId", binding.getUserId())
                            .put("username", binding.getUsername())
                            .put("controllerId", binding.getControllerId())
                            .put("ready", binding.isReady())
                            .put("disconnected", !binding.isConnected())
                            .put("score", 0.0)));

            // Re-send the current active question so a freshly opened controller does not miss the MQTT start event.
            gameService.fetchCurrentQuestion(questionResult -> {
                if (questionResult.failed()) {
                    return;
                }

                JsonObject question = questionResult.result();
                mqttService.publishGameState(
                        "QUESTION",
                        question.getInteger("sessionId", 0),
                        question.getInteger("questionIndex", 1),
                        question.getInteger("totalQuestions", 0)
                );
                mqttService.publishQuestion(gameStateManager.toMqttQuestionPayload(question));
            });
        });
    }

    // Handle controller pong messages received via MQTT
    private void handleControllerPong(String topic) {
        // Extract the ControllerId from the MQTT pong topic
        String controllerId = getIdFromTopic(topic, "controller", "pong");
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

    // Handle explicit controller disconnect messages when a web controller page closes.
    private void handleControllerDisconnect(String topic) {
        String controllerId = getIdFromTopic(topic, "controller", "disconnect");
        if (controllerId == null || controllerId.isBlank()) {
            logger.warn("Controller-ID konnte nicht aus dem Disconnect-Topic gelesen werden: {}", topic);
            return;
        }

        try {
            playerService.markControllerDisconnected(controllerId);
            logger.info("Controller disconnected explicitly: {}", controllerId);

            playerService.getBindingByControllerId(controllerId).ifPresent(binding -> {
                playerService.unbindController(binding.getUserId(), unbindResult -> {
                    if (unbindResult.failed()) {
                        logger.warn("Controller {} could not be unbound after disconnect: {}", controllerId, unbindResult.cause().getMessage());
                    }
                });

                lobbyDbService.leavePlayerByIdpUser(binding.getUserId(), leaveResult -> {
                    if (leaveResult.failed()) {
                        logger.warn("Player {} could not leave active sessions after disconnect: {}", binding.getUserId(), leaveResult.cause().getMessage());
                    }
                });

                eventBus.publish("game.ready.changed", new JsonObject()
                        .put("controllerId", controllerId)
                        .put("playerId", binding.getUserId())
                        .put("reason", "explicit-disconnect"));
            });
        } catch (RuntimeException ex) {
            logger.warn("Disconnect fuer Controller {} konnte nicht verarbeitet werden: {}", controllerId, ex.getMessage());
        }
    }

    // Handle RFID scans from hardware controllers and bind/login users through the IdP.
    private void handleControllerRfid(String topic, Buffer payload) {
        String controllerId = getIdFromTopic(topic, "controller", "rfid");
        if (controllerId == null || controllerId.isBlank()) {
            logger.warn("Controller-ID konnte nicht aus dem RFID-Topic gelesen werden: {}", topic);
            return;
        }

        JsonObject body = parsePayload(payload);
        if (body == null) {
            logger.warn("Ungueltiges JSON beim RFID Login fuer Controller {}", controllerId);
            mqttService.publishControllerMessage(controllerId, "error", "Invalid RFID payload");
            return;
        }

        String rfidTag = body.getString("rfidTag");
        if (rfidTag == null || rfidTag.isBlank()) {
            mqttService.publishControllerMessage(controllerId, "error", "RFID tag is missing");
            return;
        }

        playerService.registerController(controllerId, "HARDWARE", registerResult -> {
            if (registerResult.failed()) {
                logger.warn("RFID login failed because controller {} could not register: {}", controllerId, registerResult.cause().getMessage());
                mqttService.publishControllerMessage(controllerId, "error", "Controller registration failed");
                return;
            }

            vertx.executeBlocking(promise -> {
                try {
                    String token = authenticateByRfid(rfidTag.trim());
                    AuthorizedUser authorizedUser = resolveAuthorizedUser(token);
                    promise.complete(new JsonObject()
                            .put("token", token)
                            .put("userId", authorizedUser.userId())
                            .put("username", authorizedUser.username()));
                } catch (Exception ex) {
                    promise.fail(ex);
                }
            }, authResult -> {
                if (authResult.failed()) {
                    logger.warn("RFID login failed on controller {}: {}", controllerId, authResult.cause().getMessage());
                    mqttService.publishControllerMessage(controllerId, "error", "RFID card not recognized");
                    return;
                }

                JsonObject authPayload = (JsonObject) authResult.result();
                String userId = authPayload.getString("userId");
                String username = authPayload.getString("username");

                if (userId == null || userId.isBlank() || username == null || username.isBlank()) {
                    mqttService.publishControllerMessage(controllerId, "error", "Unable to resolve user from RFID");
                    return;
                }

                var existingBinding = playerService.getBindingByControllerId(controllerId);
                if (existingBinding.isPresent()) {
                    var binding = existingBinding.get();
                    if (!userId.equals(binding.getUserId())) {
                        mqttService.publishControllerMessage(controllerId, "error", "Controller already assigned");
                        return;
                    }

                    lobbyDbService.joinPlayerByIdpUser(userId, username, joinResult -> {
                        if (joinResult.failed()) {
                            logger.warn("RFID rejoin failed for user {}: {}", userId, joinResult.cause().getMessage());
                        }
                        if (joinResult.succeeded()) {
                            mqttService.publishControllerSession(controllerId, extractLocalPlayerId(joinResult.result()), username);
                        }
                        publishPlayerStatus(binding);
                        mqttService.publishControllerMessage(controllerId, "info", "RFID login successful");
                    });
                    return;
                }

                BindControllerRequest bindRequest = new BindControllerRequest();
                bindRequest.setUserId(userId);
                bindRequest.setUsername(username);
                bindRequest.setControllerId(controllerId);
                bindRequest.setControllerType("HARDWARE");

                playerService.bindController(bindRequest, bindResult -> {
                    if (bindResult.failed()) {
                        logger.warn("RFID bind failed for controller {} and user {}: {}", controllerId, userId, bindResult.cause().getMessage());
                        String message = bindResult.cause().getMessage() == null ? "" : bindResult.cause().getMessage();
                        if (message.toLowerCase().contains("already")) {
                            mqttService.publishControllerMessage(controllerId, "error", "Account or controller already in use");
                        } else {
                            mqttService.publishControllerMessage(controllerId, "error", "Controller bind failed");
                        }
                        return;
                    }

                    var binding = bindResult.result();
                    lobbyDbService.joinPlayerByIdpUser(userId, username, joinResult -> {
                        if (joinResult.failed()) {
                            logger.warn("RFID join failed for user {}: {}", userId, joinResult.cause().getMessage());
                        }
                        if (joinResult.succeeded()) {
                            mqttService.publishControllerSession(controllerId, extractLocalPlayerId(joinResult.result()), username);
                        }

                        publishPlayerStatus(binding);
                        eventBus.publish("game.ready.changed", new JsonObject()
                                .put("playerId", binding.getUserId())
                                .put("ready", binding.isReady())
                                .put("reason", "rfid-login"));
                        mqttService.publishControllerMessage(controllerId, "info", "RFID login successful");
                    });
                });
            });
        });
    }

    // Handle player ready messages received via MQTT
    private void handlePlayerReady(String topic, Buffer payload) {
        // Extract the playerId from the MQTT ready topic
        String playerId = getIdFromTopic(topic, "player", "ready");
        if (playerId == null) playerId = "";

        // Read the JSON payload
        JsonObject body = parsePayload(payload);
        if (body == null) {
            logger.warn("Ungueltiges JSON beim Ready fuer Spieler {}", playerId);
            return;
        }

        boolean ready = body.getBoolean("ready", false);
        String controllerId = body.getString("controllerId");

        try {
            String resolvedPlayerId = "";

            if (!playerId.isBlank() && playerService.updatePlayerReady(playerId, ready)) {
                resolvedPlayerId = playerId;
            } else if (controllerId != null && !controllerId.isBlank()) {
                var updatedBinding = playerService.updatePlayerReadyByControllerId(controllerId, ready);
                if (updatedBinding.isPresent()) {
                    resolvedPlayerId = updatedBinding.get().getUserId();
                }
            }

            if (resolvedPlayerId.isBlank()) {
                logger.warn("Ready update ignored because no player binding was resolved. topicPlayerId={}, controllerId={}",
                        playerId, controllerId);
                return;
            }

            final String finalResolvedPlayerId = resolvedPlayerId;
            logger.info("Ready-Status gesetzt: playerId={}, controllerId={}, ready={}", finalResolvedPlayerId, controllerId, ready);
            playerService.getActiveLobbyPlayers().stream()
                    .filter(binding -> finalResolvedPlayerId.equals(binding.getUserId()))
                    .findFirst()
                    .ifPresent(this::publishPlayerStatus);
            eventBus.publish("game.ready.changed", new JsonObject()
                    .put("playerId", finalResolvedPlayerId)
                    .put("ready", ready));
        } catch (RuntimeException ex) {
            logger.warn("Ready fuer Spieler {} konnte nicht verarbeitet werden: {}", playerId, ex.getMessage());
        }
    }

    // Handle player answer messages received via MQTT
    private void handlePlayerAnswer(String topic, Buffer payload) {
        // For now we assume the ID in the topic is the numeric userId.
        String playerId = getIdFromTopic(topic, "player", "answer");
        if (playerId == null || playerId.isBlank()) {
            logger.warn("Player-ID konnte nicht aus dem Answer-Topic gelesen werden: {}", topic);
            return;
        }

        Long userId;
        try {
            userId = Long.parseLong(playerId);
        } catch (NumberFormatException ex) {
            logger.warn("Player-ID ist keine gueltige userId: {}", playerId);
            return;
        }

        // Read the JSON payload.
        JsonObject body = parsePayload(payload);
        if (body == null) {
            logger.warn("Ungueltiges JSON bei Answer fuer Spieler {}", playerId);
            return;
        }

        Long questionId = body.getLong("questionId");
        String selectedOption = body.getString("selectedOption");
        Integer responseTimeMs = body.getInteger("responseTimeMs");

        // Pass the answer to the game service for validation and saving.
        gameService.submitAnswer(userId, questionId, selectedOption, responseTimeMs, result -> {
            if (result.failed()) {
                logger.warn("Answer fuer Spieler {} konnte nicht verarbeitet werden: {}", playerId, result.cause().getMessage());
                return;
            }

            // publish the result for the player to MQTT clients using the MqttService
            JsonObject playerResult = result.result().copy().put("playerId", playerId);
            mqttService.publishPlayerResult(playerId, playerResult);
            logger.info("Answer verarbeitet und Result gesendet: {}", playerResult.encode());
        });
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

    /**
     * Extracts the ID from the MQTT topic based on the expected pattern for the given type and action.
     * @param topic The MQTT topic to extract the ID from
     * @param type The type of the topic (e.g. "controller" or "player")
     * @param action The action of the topic (e.g. "register", "pong", "ready", "answer")
     */
    private String getIdFromTopic(String topic, String type, String action) {
        String prefix = MqttTopics.getPrefix() + type + "/"; // Set the expected prefix based on the type
        if (topic == null || !topic.startsWith(prefix) || !topic.endsWith("/" + action)) {
            return null;
        }

        // Remove the prefix and action suffix from the topic to isolate the ID
        String rest = topic.substring(prefix.length());
        String[] parts = rest.split("/");
        if (parts.length < 2) return null;

        return parts[0]; // The ID is the first part before the action
    }

    // Identify if the topic matches the expected pattern for controller registration
    private boolean isControllerRegisterTopic(String topic) {
        return topic.startsWith(MqttTopics.getPrefix() + "controller/") && topic.endsWith("/register");
    }

    // Identify if the topic matches the expected pattern for controller pong responses
    private boolean isControllerPongTopic(String topic) {
        return topic.startsWith(MqttTopics.getPrefix() + "controller/") && topic.endsWith("/pong");
    }

    // Identify if the topic matches the expected pattern for explicit controller disconnects.
    private boolean isControllerDisconnectTopic(String topic) {
        return topic.startsWith(MqttTopics.getPrefix() + "controller/") && topic.endsWith("/disconnect");
    }

    private boolean isControllerRfidTopic(String topic) {
        return topic.startsWith(MqttTopics.getPrefix() + "controller/") && topic.endsWith("/rfid");
    }

    // Identify if the topic matches the expected pattern for player ready status updates
    private boolean isPlayerReadyTopic(String topic) {
        return topic.startsWith(MqttTopics.getPrefix() + "player/") && topic.endsWith("/ready");
    }

    // Identify if the topic matches the expected pattern for player answer submissions
    private boolean isPlayerAnswerTopic(String topic) {
        return topic.startsWith(MqttTopics.getPrefix() + "player/") && topic.endsWith("/answer");
    }

    private String resolveUrl(String envVar, String fallback) {
        String explicit = System.getenv(envVar);
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim();
        }
        return fallback;
    }

    private String authenticateByRfid(String rfidTag) throws Exception {
        JsonObject body = new JsonObject().put("rfidTag", rfidTag);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(idpRfidUrl))
                .timeout(Duration.ofSeconds(4))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.encode()))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("RFID authentication failed with status " + response.statusCode());
        }

        JsonObject payload = new JsonObject(response.body());
        String token = payload.getString("token");
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("RFID authentication response did not include a token");
        }
        return token;
    }

    private AuthorizedUser resolveAuthorizedUser(String token) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(idpAuthMeUrl))
                .timeout(Duration.ofSeconds(4))
                .header("Authorization", TOKEN_TYPE_BEARER + " " + token)
                .GET()
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("IDP /auth/me failed with status " + response.statusCode());
        }

        JsonObject payload = new JsonObject(response.body());
        String userId = payload.getString("id");
        String username = payload.getString("username");
        if (userId == null || userId.isBlank() || username == null || username.isBlank()) {
            throw new IllegalStateException("IDP /auth/me response is missing required fields");
        }
        return new AuthorizedUser(userId.trim(), username.trim());
    }

    private void publishPlayerStatus(com.example.player.model.PlayerBinding binding) {
        eventBus.publish("mqtt.player.status", new JsonObject()
                .put("playerId", binding.getUserId())
                .put("username", binding.getUsername())
                .put("controllerId", binding.getControllerId())
                .put("ready", binding.isReady())
                .put("disconnected", !binding.isConnected())
                .put("score", 0.0));
    }

    private String extractLocalPlayerId(JsonObject joinPayload) {
        if (joinPayload == null) {
            return "";
        }

        Object raw = joinPayload.getValue("userId");
        if (raw == null) {
            return "";
        }
        return String.valueOf(raw);
    }

    private record AuthorizedUser(String userId, String username) {
    }
}
