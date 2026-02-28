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


}