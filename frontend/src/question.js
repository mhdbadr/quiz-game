import { qs, readStorage, escapeHtml } from "./util.js";

// if server connection is not yet established, show a fallback question
const FALLBACK_QUESTION = {
    index: 1,
    total: 1,
    text: "Das Spiel wurde gestartet. Diese Fragenseite ist jetzt eingebunden.",
    category: "Allgemein",
    difficulty: "medium",
    answers: [
        "Antwort A",
        "Antwort B",
        "Antwort C",
        "Antwort D",
    ],
};

// select all UI elements
const ui = {
    meName: qs("#meName"),
    timer: qs("#timer"),
    progressTitle: qs("#progressTitle"),
    questionText: qs("#questionText"),
    metaLine: qs("#metaLine"),
    answers: qs("#answers"),
    statusLine: qs("#statusLine"),
    backButton: qs("#backBtn"),
};

// initialize the question page
initializeQuestionPage();

function initializeQuestionPage() {
    renderCurrentPlayer();
    renderQuestion(FALLBACK_QUESTION);
    registerEvents();
    startLocalTimer(30);
}

// set up event listeners for UI interactions
function registerEvents() {
    // navigate back to the lobby when the back button is clicked
    ui.backButton.addEventListener("click", () => {
        window.location.href = "../public/lobby.html";
    });
}

// render the current player's name in the UI
function renderCurrentPlayer() {
    const playerName = readStorage("lobby.playerName") || "Spieler";
    ui.meName.innerHTML = `<b>${escapeHtml(playerName)}</b>`;
}

// show the fallback question until the server sends the real one
function renderQuestion(question) {
    // update the UI with the question details
    ui.progressTitle.textContent = `Frage ${question.index}/${question.total}`;
    ui.questionText.textContent = question.text;
    ui.metaLine.textContent = `Kategorie: ${question.category} | Schwierigkeit: ${question.difficulty}`;
    ui.statusLine.textContent = "Waehle eine Antwort aus.";
    ui.answers.innerHTML = "";

    // create buttons for each answer and add click event listeners
    question.answers.forEach((answer, index) => {
        const button = document.createElement("button");
        button.type = "button";
        button.className = "answer-btn";
        button.innerHTML = `<span class="answer-key">${String.fromCharCode(65 + index)}</span><span>${escapeHtml(answer)}</span>`;
        button.addEventListener("click", () => {
            ui.answers.querySelectorAll(".answer-btn").forEach((item) => item.classList.remove("selected"));
            button.classList.add("selected");
            ui.statusLine.textContent = `Antwort ${String.fromCharCode(65 + index)} ausgewaehlt.`;
        });
        ui.answers.append(button);
    });
}

// start a local timer that counts down from the specified number of seconds
function startLocalTimer(seconds) {
    // initialize the remaining time and update the UI
    let remaining = seconds;
    ui.timer.textContent = String(remaining);

    // set up an interval to update the timer every second
    window.setInterval(() => {
        remaining = Math.max(remaining - 1, 0);
        ui.timer.textContent = String(remaining);
    }, 1000);
}
