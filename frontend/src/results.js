import { API_BASE, qs, readStorage, clearStorageKey, escapeHtml, fetchJson } from "./util.js";

const GAME_API_BASE = `${API_BASE}/game`;
const urlParams = new URLSearchParams(window.location.search);

// Store the current player and the last finished session from local storage.
const state = {
    playerName: readStorage("lobby.playerName") || "-",
    playerId: Number(readStorage("lobby.playerId") || 0),
    sessionId: urlParams.get("sessionId") || readStorage("game.lastSessionId"),
};

// References to the elements that are updated on the results page.
const ui = {
    meLabel: qs("#meLabel"),
    title: qs("#resultTitle"),
    status: qs("#resultStatus"),
    resultTable: qs("#resultTable"),
    refreshButton: qs("#refreshResultsBtn"),
    highscoresButton: qs("#highscoresBtn"),
    lobbyButton: qs("#lobbyBtn"),
    backLobbyButton: qs("#backLobbyBtn"),
    logoutButton: qs("#logoutBtn"),
};

initializeResultsPage().catch((error) => {
    setStatus(error.message || "Rundenergebnisse konnten nicht geladen werden.");
});

// Prepare the page and load the saved round results from the backend.
async function initializeResultsPage() {
    renderCurrentPlayerLabel();
    registerEvents();
    await loadResults();
}

// Register the buttons for refresh, navigation and logout.
function registerEvents() {
    ui.refreshButton.addEventListener("click", async () => {
        await loadResults();
        setStatus("Rundenergebnisse aktualisiert.");
    });

    ui.lobbyButton.addEventListener("click", () => {
        window.location.href = "../public/lobby.html";
    });

    ui.backLobbyButton.addEventListener("click", () => {
        window.location.href = "../public/lobby.html";
    });

    ui.highscoresButton.addEventListener("click", () => {
        window.location.href = "../public/highscore.html";
    });

    ui.logoutButton.addEventListener("click", () => {
        clearStorageKey("lobby.playerId");
        clearStorageKey("lobby.playerName");
        clearStorageKey("game.lastSessionId");
        window.location.href = "../public/lobby.html";
    });
}

// Load the saved results for the last finished session.
async function loadResults() {
    if (!state.sessionId) {
        throw new Error("Keine Session-ID fuer die Rundenergebnisse gefunden.");
    }

    const response = await fetchJson(`${GAME_API_BASE}/results?sessionId=${encodeURIComponent(state.sessionId)}`);
    renderResults(Array.isArray(response.results) ? response.results : []);
    ui.title.textContent = `Ergebnisse der Runde`;
    setStatus(`${response.count || 0} Spieler angezeigt.`);
}

// Render the ranking table and highlight the current player.
function renderResults(results) {
    ui.resultTable.innerHTML = "";

    if (results.length === 0) {
        ui.resultTable.innerHTML = "<tr><td colspan='4' class='muted'>Keine Rundenergebnisse vorhanden.</td></tr>";
        return;
    }

    for (const entry of results) {
        const row = document.createElement("tr");
        const isMe = Number(entry.userId || 0) === state.playerId;

        row.innerHTML = `
            <td><span class="rank-badge">${Number(entry.rank || 0)}</span></td>
            <td><strong>${escapeHtml(entry.username || "-")}${isMe ? " (du)" : ""}</strong></td>
            <td class="score-cell">${formatScore(entry.points)}</td>
            <td class="time-cell">${escapeHtml(formatTime(entry.responseTimeMs))}</td>
        `;

        if (isMe) {
            row.classList.add("is-me");
        }

        ui.resultTable.append(row);
    }
}

// Show scores with two decimal places.
function formatScore(score) {
    return Number(score || 0).toFixed(2);
}

// Convert milliseconds to seconds for the table.
function formatTime(responseTimeMs) {
    return `${(Number(responseTimeMs || 0) / 1000).toFixed(1)} s`;
}

function renderCurrentPlayerLabel() {
    ui.meLabel.innerHTML = `<b>${escapeHtml(state.playerName)}</b>`;
}

// Show a short status message below the table.
function setStatus(message) {
    ui.status.textContent = `Runde: ${message}`;
}
