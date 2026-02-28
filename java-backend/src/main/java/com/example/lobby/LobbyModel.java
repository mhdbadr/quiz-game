package com.example.lobby;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

public class LobbyModel {

    // Atomic counter to generate unique player IDs
    private final AtomicInteger playerCounter = new AtomicInteger(1);
    // Maps to track players and their assigned controllers
    private final Map<String, JsonObject> playersById = new LinkedHashMap<>();
    // Map to track player names and their corresponding IDs
    private final Map<String, String> playersByName = new LinkedHashMap<>();
    // Map to track controller assignments to player IDs
    private final Map<String, String> controllerAssignments = new LinkedHashMap<>();

    // Available controllers
    private final List<String> availableControllers = List.of(
            "CTRL-1",
            "CTRL-2",
            "CTRL-3",
            "CTRL-4"
    );
    private int questionCount = 5;

    // Predefined categories and difficulties for quiz questions
    private Set<String> categories = new LinkedHashSet<>(List.of(
            "Programmierung",
            "Datenbanken",
            "Web-Technologien",
            "Netzwerke",
            "Betriebssysteme",
            "IT-Sicherheit",
            "Algorithmen",
            "Software Engineering",
            "Embedded Systems",
            "Linux & Tools"
    ));
    private Set<String> difficulties = new LinkedHashSet<>(List.of("easy", "medium", "hard"));
    private boolean started = false;

    // joinPlayer method to handle player joining the lobby
    public synchronized JsonObject joinPlayer(String requestedName) {
        // Normalize the requested name
        String normalizedName = normalizeName(requestedName);
        // Check if a player with the same normalized name already exists
        String existingId = playersByName.get(normalizedName.toLowerCase(Locale.ROOT));

        // If a player with the same name exists, return their existing information
        if (existingId != null) { return playersById.get(existingId).copy(); }

        // If the name is unique, create a new player entry
        String playerId = "p" + playerCounter.getAndIncrement();
        // Create a new JsonObject for the player with default values
        JsonObject player = new JsonObject()
                .put("id", playerId)
                .put("name", normalizedName)
                .put("ready", false)
                .put("controllerId", (String) null)
                .put("rfid", "")
                .put("score", 0);

        playersById.put(playerId, player); // Store the player information by ID
        playersByName.put(normalizedName.toLowerCase(Locale.ROOT), playerId);

        return player.copy();
    }

    // method to toggle the ready status of a player
    public synchronized JsonObject toggleReady(String playerId) {
        // Get the player information by ID
        JsonObject player = getRequiredPlayer(playerId);
        // Toggle the "ready" status of the player
        player.put("ready", !player.getBoolean("ready", false));
        return player.copy();
    }

    // method to assign a controller to a player
    public synchronized JsonObject assignController(String playerId, String controllerId) {
        JsonObject player = getRequiredPlayer(playerId);

        // Check if the requested controller is available
        if (!availableControllers.contains(controllerId)) {
            throw new IllegalArgumentException("Controller nicht verfuegbar: " + controllerId);
        }

        // Remove any previous controller assignment for this player
        String previouslySelected = player.getString("controllerId");
        if (previouslySelected != null && !previouslySelected.isBlank()) {
            controllerAssignments.remove(previouslySelected);
        }

        // Check if the requested controller is already occupied by another player
        String occupyingPlayerId = controllerAssignments.get(controllerId);
        if (occupyingPlayerId != null && !occupyingPlayerId.equals(playerId)) {
            throw new IllegalStateException("Controller ist bereits belegt.");
        }

        // Assign the controller to the player and update the mappings
        controllerAssignments.put(controllerId, playerId);
        player.put("controllerId", controllerId);

        return player.copy();
    }

    // method to set the RFID for a player
    public synchronized JsonObject setRfid(String playerId, String rfid) {
        // Get the player information by ID
        JsonObject player = getRequiredPlayer(playerId);
        // Set the RFID value for the player, trimming whitespace and handling null values
        player.put("rfid", rfid == null ? "" : rfid.trim());
        return player.copy();
    }

    // method to update the game configuration based on the provided JSON object
    public synchronized JsonObject updateConfig(JsonObject config) {
        // Update the question count
        Integer requestedQuestionCount = config.getInteger("questionCount");
        if (requestedQuestionCount != null) {
            if (requestedQuestionCount != 5 && requestedQuestionCount != 10 && requestedQuestionCount != 20) {
                throw new IllegalArgumentException("questionCount muss 5, 10 oder 20 sein.");
            }
            questionCount = requestedQuestionCount;
        }

        // Update the categories
        JsonArray requestedCategories = config.getJsonArray("categories");
        if (requestedCategories != null) {
            Set<String> nextCategories = new LinkedHashSet<>();
            for (Object entry : requestedCategories) {
                if (entry instanceof String str && !str.isBlank()) {
                    nextCategories.add(str.trim());
                }
            }
            if (nextCategories.isEmpty()) {
                throw new IllegalArgumentException("Mindestens eine Kategorie muss ausgewaehlt sein.");
            }
            categories = nextCategories;
        }

        // Update the difficulties
        JsonArray requestedDifficulties = config.getJsonArray("difficulties");
        if (requestedDifficulties != null) {
            // Create a new set to hold the next difficulties
            Set<String> nextDifficulties = new LinkedHashSet<>();
            for (Object entry : requestedDifficulties) {
                if (entry instanceof String str && !str.isBlank()) {
                    nextDifficulties.add(str.trim());
                }
            }
            if (nextDifficulties.isEmpty()) {
                throw new IllegalArgumentException("Mindestens ein Schwierigkeitsgrad muss ausgewaehlt sein.");
            }
            difficulties = nextDifficulties;
        }

        return currentConfig();
    }

    // startGame method to start the game if conditions are met
    public synchronized JsonObject startGame() {
        // Count the number of players who are marked as ready
        long readyPlayers = playersById.values().stream()
                .filter(player -> player.getBoolean("ready", false))
                .count();

        // Check if there are any players in the lobby and if at least one player is ready
        if (playersById.isEmpty()) { throw new IllegalStateException("Kein Spieler in der Lobby."); }
        if (readyPlayers == 0) {
            throw new IllegalStateException("Mindestens ein Spieler muss ready sein.");
        }

        started = true;
        return new JsonObject()
                .put("started", true)
                .put("readyPlayers", readyPlayers)
                .put("questionCount", questionCount);
    }

    // method to get the current configuration of the game
    public synchronized JsonObject currentState(String requestedPlayerId) {
        JsonArray players = new JsonArray();
        // Add a copy of each player's information to the players array
        playersById.values().forEach(player -> players.add(player.copy()));

        JsonArray controllers = new JsonArray();
        // Add information about each available controller and its assigned player
        for (String controllerId : availableControllers) {
            String playerId = controllerAssignments.get(controllerId);
            JsonObject controller = new JsonObject()
                    .put("id", controllerId)
                    .put("assignedPlayerId", playerId);

            if (playerId != null) {
                JsonObject assigned = playersById.get(playerId);
                controller.put("assignedPlayerName", assigned.getString("name"));
            }

            controllers.add(controller);
        }
        // Determine the information for the requesting player
        JsonObject me = null;
        if (requestedPlayerId != null && !requestedPlayerId.isBlank()) {
            JsonObject player = playersById.get(requestedPlayerId);
            if (player != null) {
                me = player.copy();
            }
        }

        return new JsonObject()
                .put("started", started)
                .put("config", currentConfig())
                .put("players", players)
                .put("controllers", controllers)
                .put("me", me)
                .put("canStart", canStart());
    }

    // get the current game configuration as a JSON object
    private JsonObject currentConfig() {
        return new JsonObject()
                .put("questionCount", questionCount)
                .put("categories", new JsonArray(new ArrayList<>(categories)))
                .put("difficulties", new JsonArray(new ArrayList<>(difficulties)));
    }

    // check if the game can be started based on the current state of the lobby
    private boolean canStart() {
        if (playersById.isEmpty()) { return false; }
        return playersById.values().stream().anyMatch(player -> player.getBoolean("ready", false));
    }

    // get the required player information by ID
    private JsonObject getRequiredPlayer(String playerId) {
        if (playerId == null || playerId.isBlank()) {
            throw new IllegalArgumentException("playerId fehlt.");
        }
        JsonObject player = playersById.get(playerId);
        if (player == null) {
            throw new IllegalArgumentException("Spieler nicht gefunden.");
        }
        return player;
    }

    // normalize the requested player name
    private String normalizeName(String requestedName) {
        if (requestedName == null || requestedName.isBlank()) {
            return "Gast" + playerCounter.get();
        }
        return requestedName.trim();
    }
}