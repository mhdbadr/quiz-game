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

}