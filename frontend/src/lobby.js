import { LOBBY_API_BASE, qs, qsa, readStorage, writeStorage, clearStorageKey,
getCheckboxValues, fetchJson, postJson, escapeHtml, } from "./util.js";

// state of the lobby page
const state = {
  player: {
    id: readStorage("lobby.playerId"),
    name: readStorage("lobby.playerName"),
  },
  selectedQuestionCount: 5,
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
    dashboardButton: qs("#dashboardBtn") || qs("#dasboardBtn"),
    highscoresButton: qs("#highscoresBtn"),
};

// initialize the lobby page and catch any errors to display in the lobby status
initializeLobbyPage().catch((error) => {
    setLobbyStatus(error.message || "Initialisierung fehlgeschlagen.");
});

// initialize the lobby page
async function initializeLobbyPage() {
    ensurePlayerName();
    registerEvents();

    // Load initial data and render the lobby
    await joinLobby();
    await joinDatabaseLobby();
    await loadCategories();
    await refreshLobby();

    // refresh the lobby every 3 seconds to get updates from other players
    setInterval(async () => {
        try {
        await refreshLobby();
        } catch (error) {
            setLobbyStatus(error.message || "Lobby konnte nicht aktualisiert werden.");
        }
    }, 3000);
}

// Event listeners for the lobby page controls.
function registerEvents() {
    ui.modeRow.addEventListener("click", onModeClick);

    ui.refreshButton.addEventListener("click", async () => {
        await refreshLobby();
        setLobbyStatus("Lobby aktualisiert.");
    });

    ui.toggleReadyButton.addEventListener("click", async () => {
        try {
            // Keep DB lobby state in sync.
            await postJson(`${LOBBY_API_BASE}/players/toggle-ready`, { username: state.player.name });

            // Keep in-memory lobby state in sync (required for /start validation).
            await postJson(`${LOBBY_API_BASE}/toggle-ready`, { playerId: state.player.id });

            await refreshLobby();
            setLobbyStatus("Ready-Status aktualisiert.");
        } catch (error) {
            setLobbyStatus(error.message || "Ready-Status konnte nicht aktualisiert werden.");
        }
    });

  ui.startButton.addEventListener("click", async () => {
    try {
      await syncReadyStateBeforeStart();
      await sendLobbyConfig();
      const response = await postJson(`${LOBBY_API_BASE}/start`, {});
      await refreshLobby();
      setLobbyStatus(response.message || "Spiel gestartet.");
        } catch (error) {
            setLobbyStatus(error.message || "Spiel konnte nicht gestartet werden.");
        }
    });

    ui.logoutButton.addEventListener("click", () => {
        clearStorageKey("lobby.playerId");
        clearStorageKey("lobby.playerName");
        window.location.reload();
    });

    if (ui.dashboardButton) {
        ui.dashboardButton.addEventListener("click", () => {
        window.alert("Dashboard folgt im naechsten Schritt.");
        });
    }

    if (ui.highscoresButton) {
        ui.highscoresButton.addEventListener("click", () => {
        window.alert("Highscores folgen im naechsten Schritt.");
        });
    }
}

// Handle clicks on the question count mode pills.
function onModeClick(event) {
    // Find the closest pill element that was clicked.
    const clickedPill = event.target.closest(".pill");
    if (!clickedPill) { return; }

    // select all pills and remove the active class, then add it to the clicked pill
    qsa("#modeRow .pill").forEach((pill) => pill.classList.remove("active"));
    clickedPill.classList.add("active");
    state.selectedQuestionCount = Number(clickedPill.dataset.mode);
}

// add the player to the lobby
async function joinLobby() {
    const response = await postJson(`${LOBBY_API_BASE}/join`, { name: state.player.name, });

    // if the response doesn't contain a player ID, something went wrong
    if (!response.player?.id) {
        throw new Error("Join fehlgeschlagen.");
    }

    state.player.id = response.player.id;
    state.player.name = response.player.name;
    persistPlayer();
    renderCurrentPlayerLabel();
}

// add the player to the lobby in the database
async function joinDatabaseLobby() {
    // send a POST request to the API to join the lobby with the player's name
    await postJson(`${LOBBY_API_BASE}/players/join`, { username: state.player.name, });
}

// Refresh the lobby state from the API and update the UI
async function refreshLobby() {
    const query = state.player.id ? `?playerId=${state.player.id}` : "";

  const [memoryLobby, dbLobby] = await Promise.all([
    fetchJson(`${LOBBY_API_BASE}/state${query}`),
    fetchJson(`${LOBBY_API_BASE}/players`),
  ]);

  if (memoryLobby.config) {
    applyConfigToForm(memoryLobby.config);
  }

  if (memoryLobby.me) {
    state.player.id = memoryLobby.me.id;
    state.player.name = memoryLobby.me.name;
    persistPlayer();
    renderCurrentPlayerLabel();
  }

  renderPlayers(dbLobby.players || []);
}

// Syncs ready state between DB lobby and in-memory lobby before starting the game.
async function syncReadyStateBeforeStart() {
  const query = state.player.id ? `?playerId=${encodeURIComponent(state.player.id)}` : "";
  const [memoryLobby, dbLobby] = await Promise.all([
    fetchJson(`${LOBBY_API_BASE}/state${query}`),
    fetchJson(`${LOBBY_API_BASE}/players`),
  ]);

  const memoryReady = Boolean(memoryLobby?.me?.ready);
  const dbPlayer = (dbLobby.players || []).find(
    (p) => String(p.username).toLowerCase() === String(state.player.name).toLowerCase()
  );
  const dbReady = Boolean(dbPlayer?.ready);

  // If DB says ready but memory says not ready, sync memory once.
  if (!memoryReady && dbReady && state.player.id) {
    await postJson(`${LOBBY_API_BASE}/toggle-ready`, { playerId: state.player.id });
  }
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

// Load difficulties from the API and render them as checkboxes.
async function sendLobbyConfig() {
    await postJson(`${LOBBY_API_BASE}/config`, {
        playerId: state.player.id,
        config: {
        questionCount: state.selectedQuestionCount,
        categories: getCheckboxValues(ui.categoryList),
        difficulties: getCheckboxValues(ui.difficultyList),
        },
    });
}

// ---------- Rendering ----------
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
    // Set the selected question count based on the config
    if (config.questionCount) {
        state.selectedQuestionCount = Number(config.questionCount);
    }
    // Update the active state of the mode pills
    qsa("#modeRow .pill").forEach((pill) => {
        pill.classList.toggle("active", Number(pill.dataset.mode) === state.selectedQuestionCount);
    });
    // Update the checkboxes for categories and difficulties based on the config
    const selectedCategories = new Set(config.categories || []);
    // Loop through all category checkboxes and set their state
    ui.categoryList.querySelectorAll("input[type='checkbox']").forEach((input) => {
    input.checked = selectedCategories.has(input.value);
    });

    // Loop through all difficulty checkboxes and set their state
    const selectedDifficulties = new Set(config.difficulties || []);
    ui.difficultyList.querySelectorAll("input[type='checkbox']").forEach((input) => {
        input.checked = selectedDifficulties.has(input.value);
    });
}

// ensure the player has a name, either from storage or by asking the user
function ensurePlayerName() {
    // if we already have a name in the state, use it and render the label
    if (state.player.name) {
        renderCurrentPlayerLabel();
        return;
    }
    // otherwise, ask the user for a name
    const userInput = window.prompt("Dein Spielername:", "Spieler") ;
    state.player.name = userInput.trim();
    writeStorage("lobby.playerName", state.player.name);
    renderCurrentPlayerLabel();
}

// save the current player's ID and name to local storage
function persistPlayer() {
  writeStorage("lobby.playerId", state.player.id);
  writeStorage("lobby.playerName", state.player.name);
}

// Update the label that shows the current player's name.
function renderCurrentPlayerLabel() { ui.meLabel.innerHTML = `<b>${escapeHtml(state.player.name)}</b>`; }

// Display a status message in the lobby status area.
function setLobbyStatus(message) { ui.lobbyStatus.textContent = `Lobby: ${message}`; }
