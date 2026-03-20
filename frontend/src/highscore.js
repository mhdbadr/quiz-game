import { API_BASE, fetchJson, qs, readStorage, clearStorageKey, escapeHtml, parseJsonResponse } from "./util.js";

// Base URL for the highscore API endpoints
const HIGHSCORE_API_BASE = `${API_BASE}/highscores`;

// Storage keys for the authentication token and bound controller information.
const TOKEN_STORAGE_KEY = "idp_access_token";
const BOUND_CONTROLLER_ID_KEY = "bound_controller_id";
const BOUND_CONTROLLER_TYPE_KEY = "bound_controller_type";
const authToken = sessionStorage.getItem(TOKEN_STORAGE_KEY) || localStorage.getItem(TOKEN_STORAGE_KEY);

// state of the highscore page
const state = {
    playerName: readStorage("lobby.playerName") || "-",
    selectedRoundLength: "Q5",
};

// references to the highscore page elements
const ui = {
    meLabel: qs("#meLabel"),
    highscoreTable: qs("#highscoreTable"),
    status: qs("#hsStatus"),
    roundInfo: qs("#roundInfo"),
    tableTitle: qs("#tableTitle"),
    scoreTabs: qs("#scoreTabs"),
    refreshButton: qs("#refreshHighBtn"),
    backLobbyButton: qs("#backLobbyBtn"),
    lobbyButton: qs("#lobbyBtn"),
    logoutButton: qs("#logoutBtn"),
};

initializeHighscorePage().catch((error) => {
    // If initialization fails, show an error message in the status area.
    setStatus(error.message || "Highscores konnten nicht geladen werden.");
});

// initialize the highscore page
async function initializeHighscorePage() {
    renderCurrentPlayerLabel(); // Show the current player's name at the top.
    registerEvents(); // Set up event listeners for the controls.
    await loadHighscores(); // Load and display the highscores for the round length.
}

// Event listeners for the highscore page controls.
function registerEvents() {
    // Selected round length tab and reload highscores when a tab is clicked.
    ui.scoreTabs.addEventListener("click", async (event) => {
        const clickedTab = event.target.closest(".score-tab");
        if (!clickedTab) return;
        // Update the selected round length in the state and reload highscores.
        state.selectedRoundLength = clickedTab.dataset.roundLength;
        renderActiveTab(); // Update the active state of the tabs.
        updateHeadline(); // Update the headline to match the selected round length.
        try {
            await loadHighscores(); // Load and display the highscores for the new round length.
        } catch (error) {
            setStatus(error.message || "Highscores konnten nicht geladen werden.");
        }
    });

    // Refresh button to reload the highscores for the current round length.
    ui.refreshButton.addEventListener("click", async () => {
        await loadHighscores();
        setStatus("Highscores aktualisiert.");
    });

    // Back to lobby button to return to the lobby page.
    ui.backLobbyButton.addEventListener("click", () => {
        window.location.href = "../pages/lobby.html";
    });

    // Lobby button to return to the lobby page
    if (ui.lobbyButton) {
        ui.lobbyButton.addEventListener("click", () => {
            window.location.href = "../pages/lobby.html";
        });
    }

    // Logout button to release the controller, clear session data and return to login.
    ui.logoutButton.addEventListener("click", () => {
        void logoutAndReleaseController();
    });
}

// Load highscores from the backend and render the table.
async function loadHighscores() {
    const response = await fetchJson(`${HIGHSCORE_API_BASE}?roundLength=${encodeURIComponent(state.selectedRoundLength)}`);
    renderHighscores(Array.isArray(response.highscores) ? response.highscores : []);
    updateHeadline();
    setStatus(`${response.count || 0} Eintraege geladen.`);
}

// Render all highscore rows in the table.
function renderHighscores(highscores) {
    ui.highscoreTable.innerHTML = "";

    if (highscores.length === 0) {
        ui.highscoreTable.innerHTML = "<tr><td colspan='4' class='muted'>Noch keine Highscores vorhanden.</td></tr>";
        return;
    }

    for (const entry of highscores) {
        const row = document.createElement("tr");
        row.innerHTML = `
            <td><span class="rank-badge">${Number(entry.rank || 0)}</span></td>
            <td>
                <div class="user-meta">
                    <strong>${escapeHtml(entry.username || "-")}</strong>
                    <span>${escapeHtml(entry.roundLength || "-")}</span>
                </div>
            </td>
            <td class="score-cell">${formatScore(entry.score)}</td>
            <td class="time-cell">${escapeHtml(formatTime(entry.responseTimeMs))}</td>
        `;
        ui.highscoreTable.append(row);
    }
}

// Format the score with one decimal place.
function formatScore(score) {
    return Number(score || 0).toFixed(2);
}

// Format milliseconds as seconds for the table.
function formatTime(responseTimeMs) {
    const milliseconds = Number(responseTimeMs || 0);
    const seconds = milliseconds / 1000;
    return `${seconds.toFixed(1)} s`;
}

// Update the active state of the filter tabs.
function renderActiveTab() {
    document.querySelectorAll(".score-tab").forEach((tab) => {
        tab.classList.toggle("active", tab.dataset.roundLength === state.selectedRoundLength);
    });
}

// Update the title above the table to match the selected round length.
function updateHeadline() {
    const label = roundLengthLabel(state.selectedRoundLength);
    ui.tableTitle.textContent = `Beste Spieler für ${label}`;
    ui.roundInfo.textContent = `Rundenlänge: ${state.selectedRoundLength}`;
}

// Convert round length codes
function roundLengthLabel(roundLength) {
    if (roundLength === "Q10") {
        return "10 Fragen";
    }
    if (roundLength === "Q20") {
        return "20 Fragen";
    }
    return "5 Fragen";
}

// Update the label that shows the current player's name.
function renderCurrentPlayerLabel() {
    ui.meLabel.innerHTML = `<b>${escapeHtml(state.playerName)}</b>`;
}

// Redirect the user to the login page.
function redirectToLogin() { window.location.href = "../pages/login.html"; }

async function releaseControllerBeforeLogout() {
    if (!authToken) return;

    // Send a request to the backend to release the controller bound to the current player.
    const response = await fetch(`${API_BASE}/players/bind/me`, {
        method: "DELETE",
        headers: {
            Authorization: `Bearer ${authToken}`,
            Accept: "application/json",
        },
    });

    // the controller was successfully released, we can proceed with logout.
    if (response.status === 204) return;

    // If the controller could not be released, we still proceed with logout but show an error message.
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

// Logout the player, release the controller and clear all session data before redirecting to the login page.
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
        setStatus(error.message || "Logout fehlgeschlagen.");
        ui.logoutButton.disabled = false;
    }
}

// Display a status message in the highscore status area.
function setStatus(message) {
    ui.status.textContent = `Highscores: ${message}`;
}
