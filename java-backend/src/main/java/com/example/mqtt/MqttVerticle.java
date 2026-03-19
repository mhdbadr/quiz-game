package com.example.mqtt;

import com.example.player.PlayerService;
import io.vertx.core.eventbus.EventBus;
import io.vertx.core.json.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.vertx.core.AbstractVerticle;
import io.vertx.mqtt.MqttClient;
import io.vertx.mqtt.MqttClientOptions;

import java.util.UUID;

public class MqttVerticle extends AbstractVerticle {

    private static final Logger logger = LoggerFactory.getLogger(MqttVerticle.class);
    private static final long HEARTBEAT_INTERVAL_MS = 10_000L;
    private static final long HEARTBEAT_TIMEOUT_MS = 20_000L;

    @Override
    public void start() {

        String mqttBrokerUrl = System.getenv("MQTT_BROKER_URL") != null ? System.getenv("MQTT_BROKER_URL") : "ws://iti-mqtt.mni.thm.de:9001";
        int mqttBrokerPort = System.getenv("MQTT_BROKER_PORT") != null ? Integer.parseInt(System.getenv("MQTT_BROKER_PORT")) : 1883;
        String mqttUsername = System.getenv("MQTT_USERNAME") != null ? System.getenv("MQTT_USERNAME") : "your_mqtt_username";
        String mqttPassword = System.getenv("MQTT_PASSWORD") != null ? System.getenv("MQTT_PASSWORD") : "your_mqtt_password";

        MqttClientOptions options = new MqttClientOptions()
                .setAutoKeepAlive(true)
                .setUsername(mqttUsername)
                .setPassword(mqttPassword);

        MqttClient mqttClient = MqttClient.create(vertx, options);

        mqttClient.connect(mqttBrokerPort, mqttBrokerUrl, ar -> {
            if (ar.succeeded()) {
                logger.info("Connected to MQTT broker successfully!");

                MqttController mqttController = new MqttController(mqttClient, vertx);
                mqttController.registerEventBusConsumers();
                mqttController.registerMqttConsumers();
                startHeartbeatLoop(); // Start the heartbeat loop to monitor controller connections

            } else {
                logger.error("Failed to connect to MQTT: {}", ar.cause().getMessage());
            }
        }
        );

    }

    // Send a heartbeat ping regularly and disconnect controllers that no longer respond.
    private void startHeartbeatLoop() {
        PlayerService playerService = new PlayerService();
        EventBus eventBus = vertx.eventBus();

        // Set up a timer to send heartbeat to all controllers and check for missed heartbeats
        vertx.setPeriodic(HEARTBEAT_INTERVAL_MS, timerId -> {
            // Send a heartbeat ping to all controllers
            for (var controller : playerService.getAllControllers()) {
                eventBus.publish("mqtt.controller.ping", new JsonObject()
                        .put("controllerId", controller.getControllerId())
                        .put("requestId", UUID.randomUUID().toString())
                        .put("kind", "heartbeat"));
            }

            // Check for controllers that have missed the heartbeat and disconnect them
            for (var controller : playerService.disconnectControllersWithoutHeartbeat(HEARTBEAT_TIMEOUT_MS)) {
                logger.warn("Controller disconnected after missed heartbeat: {}", controller.getControllerId());
                eventBus.publish("game.ready.changed", new JsonObject()
                        .put("controllerId", controller.getControllerId())
                        .put("reason", "disconnect"));

                // Publish the player status with disconnected=true for any player bound to this controller
                playerService.getBindingByControllerId(controller.getControllerId()).ifPresent(binding ->
                        eventBus.publish("mqtt.player.status", new JsonObject()
                                .put("playerId", binding.getUserId())
                                .put("username", binding.getUsername())
                                .put("controllerId", binding.getControllerId())
                                .put("ready", binding.isReady())
                                .put("disconnected", true)
                                .put("score", 0.0)));
            }
        });
    }
}
