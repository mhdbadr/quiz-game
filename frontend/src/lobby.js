import { API_BASE, qs, qsa, readStorage, writeStorage, clearStorageKey,
getCheckboxValues, fetchJson, postJson, escapeHtml, parseJsonResponse } from "./util.js";

// API base URL for lobby-related requests
const LOBBY_API_BASE = `${API_BASE}/lobby`;
const TOKEN_STORAGE_KEY = "idp_access_token";
const BOUND_CONTROLLER_ID_KEY = "bound_controller_id";
const BOUND_CONTROLLER_TYPE_KEY = "bound_controller_type";
const authToken = sessionStorage.getItem(TOKEN_STORAGE_KEY) || localStorage.getItem(TOKEN_STORAGE_KEY);
// Polling intervals for refreshing the lobby state
const LOBBY_POLL_INTERVAL_MS = 3000;
const COUNTDOWN_POLL_INTERVAL_MS = 1000;


// state of the lobby page
const state = {
    player: {
        id: readStorage("lobby.playerId"),
        name: readStorage("lobby.playerName"),
    },
    selectedQuestionCount: 5,
    preserveLocalConfig: false,
    countdownWasActive: false,
    countdownActive: false,
    previousLobbyState: null,
    hasLoadedLobbyOnce: false,
    refreshInProgress: false,
    refreshTimerId: null,

};

// references to the elements
const ui = {
    meLabel: qs("#meLabel"),
    lobbyStatus: qs("#lobbyStatus"),
    playerList: qs("#playerList"),
    modeRow: qs("#modeRow"),
    categoryList: qs("#categoryList"),
    difficultyList: qs("#difficultyList"),
    refreshButton: qs("#refreshLobbyBtn"),
    toggleReadyButton: qs("#toggleReadyBtn"),
    startButton: qs("#startGameBtn"),
    logoutButton: qs("#logoutBtn"),
    highscoresButton: qs("#highscoresBtn"),
};

// initialize the lobby page and catch any errors to display in the lobby status
initializeLobbyPage().catch((error) => {
    setLobbyStatus(error.message || "Initialisierung fehlgeschlagen.");
});

// initialize the lobby page
async function initializeLobbyPage() {
    if (!authToken) {
        redirectToLogin();
        return;
    }

    ensurePlayerName();
    registerEvents();

    // Load initial data and render the lobby
    await joinLobby();
    await loadCategories();
    await refreshLobby();
}

// Event listeners for the lobby page controls.
function registerEvents() {
    ui.modeRow.addEventListener("click", onModeClick);
    // Listen for changes on the category and difficulty checkboxes to update the lobby config
    ui.categoryList.addEventListener("change", onConfigInputChange);
    ui.difficultyList.addEventListener("change", onConfigInputChange);

    ui.refreshButton.addEventListener("click", async () => {
        await refreshLobby();
        setLobbyStatus("Lobby aktualisiert.");
    });

    ui.toggleReadyButton.addEventListener("click", async () => {
        try {
            await postJson(`${LOBBY_API_BASE}/toggle-ready`, {
                username: state.player.name,
                userId: state.player.id ? Number(state.player.id) : null,
            });

            await refreshLobby();
            setLobbyStatus("Ready-Status aktualisiert.");
        } catch (error) {
            setLobbyStatus(error.message || "Ready-Status konnte nicht aktualisiert werden.");
        }
    });

    ui.startButton.addEventListener("click", async () => {
        try {
            await sendLobbyConfig();
            const response = await postJson(`${LOBBY_API_BASE}/start`, {});
            await refreshLobby();
            setLobbyStatus(response.message || "Countdown gestartet.");
        } catch (error) {
            setLobbyStatus(error.message || "Spiel konnte nicht gestartet werden.");
        }
    });

    ui.logoutButton.addEventListener("click", () => {
        void logoutAndReleaseController();
    });

    if (ui.highscoresButton) {
        ui.highscoresButton.addEventListener("click", () => {
            window.location.href = "../public/highscore.html";
        });
    }
}

// Handle clicks on the question count mode pills.
function onModeClick(event) {
    const clickedPill = event.target.closest(".pill");
    if (!clickedPill) {
        return;
    }

    // select all pills and remove the active class, then add it to the clicked pill
    qsa("#modeRow .pill").forEach((pill) => pill.classList.remove("active"));
    clickedPill.classList.add("active");
    state.selectedQuestionCount = Number(clickedPill.dataset.mode);
    state.preserveLocalConfig = true;
}

function onConfigInputChange(event) {
    if (!event.target.matches("input[type='checkbox']")) return;

    state.preserveLocalConfig = true;
}

// add the player to the lobby via the database API
async function joinLobby() {
    const response = await fetch(`${LOBBY_API_BASE}/join/me`, {
        method: "POST",
        headers: {
            "Content-Type": "application/json",
            Accept: "application/json",
            Authorization: `Bearer ${authToken}`,
        },
        body: JSON.stringify({}),
    });
    const payload = await parseJsonResponse(response);

    // if the response doesn't contain a user ID, something went wrong
    if (!payload.userId || !payload.username) {
        throw new Error("Join fehlgeschlagen.");
    }

    state.player.id = String(payload.userId);
    state.player.name = String(payload.username);
    persistPlayer();
    renderCurrentPlayerLabel();
}

// Refresh the lobby state from the API and update the UI
async function refreshLobby() {
    // prevent the lobby from being refreshed multiple times in parallel
    if (state.refreshInProgress) return;

    // set the flag to indicate that a refresh is in progress
    state.refreshInProgress = true;

    try {
    // Fetch the current lobby state from the API and update the UI accordingly
    const lobby = await fetchJson(`${LOBBY_API_BASE}/state`);
    if (lobby.config && !state.preserveLocalConfig) {
        applyConfigToForm(lobby.config);
    }
    renderPlayers(lobby.players || []);
    updateLobbyStatus(lobby);
    } finally {
        // reset the flag and schedule the next refresh regardless of success or failure
        state.refreshInProgress = false;
        scheduleNextRefresh();
    }
}

// Show the countdown in the lobby and switch to the game page after the start.
function updateLobbyStatus(lobby) {
    const previousLobbyState = state.previousLobbyState;
    // Update the countdown active state based on the lobby data
    state.countdownActive = Boolean(lobby.countdownActive);

    if (lobby.countdownActive) {
        state.countdownWasActive = true;
        setLobbyStatus(`Spiel startet in ${Number(lobby.countdownSeconds || 0)}...`);
        return;
    }

    if (state.countdownWasActive && lobby.state === "LOBBY") {
        state.countdownWasActive = false;
        setLobbyStatus("Countdown abgebrochen.");
        return;
    }

    const shouldRedirectToGame = state.hasLoadedLobbyOnce
        && previousLobbyState === "LOBBY"
        && lobby.state === "COUNTDOWN";

    state.previousLobbyState = lobby.state || null;
    state.hasLoadedLobbyOnce = true;

    if (shouldRedirectToGame) {
        redirectToGameView();
        return;
    }

    if (lobby.state === "LOBBY") {
        setLobbyStatus("Warte auf den Spielstart.");
    }
}

function redirectToGameView() {
    const boundControllerId = sessionStorage.getItem(BOUND_CONTROLLER_ID_KEY)
        || localStorage.getItem(BOUND_CONTROLLER_ID_KEY)
        || "";
    const boundControllerType = sessionStorage.getItem(BOUND_CONTROLLER_TYPE_KEY)
        || localStorage.getItem(BOUND_CONTROLLER_TYPE_KEY)
        || "";

    const isWebController = boundControllerType.toUpperCase() === "WEB"
        || boundControllerId.startsWith("web-");

    if (!isWebController) {
        window.location.href = "../public/question.html";
        return;
    }

    const controllerUrl = new URL(`http://${window.location.hostname}:81/controller.html`);
    controllerUrl.searchParams.set("id", boundControllerId || "web-controller");
    controllerUrl.searchParams.set("playerId", state.player.id || "");
    controllerUrl.searchParams.set("playerName", state.player.name || "");
    window.location.href = controllerUrl.toString();
}

// Load categories from the API and render them as checkboxes.
async function loadCategories() {
    // Fetch categories from the API.
    const data = await fetchJson(`${LOBBY_API_BASE}/categories`);
    const categories = Array.isArray(data.categories) ? data.categories : [];
    // set the innerHTML of the category list to empty before rendering new categories
    ui.categoryList.innerHTML = "";

    if (categories.length === 0) {
        ui.categoryList.innerHTML = "<div class='muted'>Keine Kategorien gefunden.</div>";
        return;
    }

    // Loop through the categories and create a checkbox for each one.
    for (const category of categories) {
        const label = document.createElement("label");
        label.className = "check";
        label.innerHTML = `<input type=\"checkbox\" value=\"${escapeHtml(category)}\" checked /> ${escapeHtml(category)}`;
        ui.categoryList.append(label);
    }
}

// Schedule the next lobby refresh based on whether the countdown is active or not.
function scheduleNextRefresh() {
    // Clear any existing timer to avoid multiple timers running simultaneously
    if (state.refreshTimerId) {
        clearTimeout(state.refreshTimerId);
    }


    const nextDelay = state.countdownActive ? COUNTDOWN_POLL_INTERVAL_MS : LOBBY_POLL_INTERVAL_MS;
    // Schedule the next refresh after the appropriate delay
    state.refreshTimerId = window.setTimeout(async () => {
        try {
            await refreshLobby();
        } catch (error) {
            setLobbyStatus(error.message || "Lobby konnte nicht aktualisiert werden.");
            scheduleNextRefresh();
        }
    }, nextDelay);
}

// send the current lobby configuration to the backend
async function sendLobbyConfig() {
    // get the selected categories and difficulties from the form controls and send them to the API
    return postJson(`${LOBBY_API_BASE}/config`, {
        // identify who is sending the config update
        playerId: state.player.id ? Number(state.player.id) : null,
        config: {
            questionCount: state.selectedQuestionCount,
            categories: getCheckboxValues(ui.categoryList),
            difficulties: getCheckboxValues(ui.difficultyList),
        },
    });
}

// show all players in the lobby with their ready status and details
function renderPlayers(players) {
    ui.playerList.innerHTML = "";

    if (players.length === 0) {
        ui.playerList.innerHTML = "<div class='muted'>Noch keine Spieler in der Lobby.</div>";
        return;
    }

    for (const player of players) {
        const row = document.createElement("div");
        row.className = "player";

        const left = document.createElement("div");
        left.className = "p-left";

        const name = document.createElement("div");
        name.className = "p-name";
        const isMe = String(player.username).toLowerCase() === String(state.player.name).toLowerCase();
        name.textContent = `${player.username}${isMe ? " (du)" : ""}`;

        const details = document.createElement("div");
        details.className = "p-sub";
        const controller = player.controllerId ? `Controller: ${player.controllerId}` : "Kein Controller";
        details.textContent = `${controller} | Score: ${Number(player.score || 0)}`;

        left.append(name, details);

        const status = document.createElement("span");
        status.className = "status";

        if (player.disconnected) {
            status.classList.add("disc");
            status.textContent = "Disconnected";
        } else if (player.ready) {
            status.classList.add("ready");
            status.textContent = "Ready";
        } else {
            status.classList.add("notready");
            status.textContent = "Not Ready";
        }

        row.append(left, status);
        ui.playerList.append(row);
    }
}

// Apply the lobby configuration to the form controls.
function applyConfigToForm(config) {
    if (config.questionCount) {
        // Update the state with the question count from the config
        state.selectedQuestionCount = Number(config.questionCount);
    }
    // Update the active state of the question
    qsa("#modeRow .pill").forEach((pill) => {
        pill.classList.toggle("active", Number(pill.dataset.mode) === state.selectedQuestionCount);
    });

    // Update the category checkboxes based on the config
    const selectedCategories = new Set(config.categories || []);
    ui.categoryList.querySelectorAll("input[type='checkbox']").forEach((input) => {
        input.checked = selectedCategories.has(input.value);
    });

    // Update the difficulty checkboxes based on the config
    const selectedDifficulties = new Set(config.difficulties || []);
    ui.difficultyList.querySelectorAll("input[type='checkbox']").forEach((input) => {
        input.checked = selectedDifficulties.has(input.value);
    });
}

// Show a temporary player label until the authenticated join returns username.
function ensurePlayerName() {
    if (state.player.name) {
        renderCurrentPlayerLabel();
        return;
    }

    state.player.name = "-";
    renderCurrentPlayerLabel();
}

function shouldRedirectToLogin(error) {
    const message = String(error?.message || "").toLowerCase();
    return message.includes("unauthorized") || message.includes("401") || message.includes("403");
}

function redirectToLogin() {
    window.location.href = "../pages/login.html";
}

async function releaseControllerBeforeLogout() {
    if (!authToken) {
        return;
    }

    const response = await fetch(`${API_BASE}/players/bind/me`, {
        method: "DELETE",
        headers: {
            Authorization: `Bearer ${authToken}`,
            Accept: "application/json",
        },
    });

    if (response.status === 204) {
        return;
    }

    let message = "Controller konnte beim Logout nicht freigegeben werden.";
    try {
        const payload = await parseJsonResponse(response);
        if (payload?.message) {
            message = payload.message;
        }
    } catch {
        // keep fallback message
    }

    throw new Error(message);
}

async function logoutAndReleaseController() {
    ui.logoutButton.disabled = true;
    try {
        await releaseControllerBeforeLogout();
        clearStorageKey("lobby.playerId");
        clearStorageKey("lobby.playerName");
        sessionStorage.removeItem(TOKEN_STORAGE_KEY);
        sessionStorage.removeItem(BOUND_CONTROLLER_ID_KEY);
        sessionStorage.removeItem(BOUND_CONTROLLER_TYPE_KEY);
        localStorage.removeItem(TOKEN_STORAGE_KEY);
        localStorage.removeItem(BOUND_CONTROLLER_ID_KEY);
        localStorage.removeItem(BOUND_CONTROLLER_TYPE_KEY);
        redirectToLogin();
    } catch (error) {
        setLobbyStatus(error.message || "Logout fehlgeschlagen.");
        ui.logoutButton.disabled = false;
    }
}

// save the current player's ID and name to local storage
function persistPlayer() {
    writeStorage("lobby.playerId", state.player.id);
    writeStorage("lobby.playerName", state.player.name);
}

// Update the label that shows the current player's name.
function renderCurrentPlayerLabel() {
    ui.meLabel.innerHTML = `<b>${escapeHtml(state.player.name)}</b>`;
}

// Display a status message in the lobby status area.
function setLobbyStatus(message) {
    ui.lobbyStatus.textContent = `Lobby: ${message}`;
}
