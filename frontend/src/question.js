import { API_BASE, qs, readStorage, escapeHtml, fetchJson, postJson } from "./util.js";

const GAME_API_BASE = `${API_BASE}/game`;
const DEFAULT_ANSWER_TIMEOUT = 30;
let answerLocked = false; // flag to prevent multiple answers
let timerId = null; // variable to hold the timer interval ID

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

initializeQuestionPage().catch((error) => {
    ui.statusLine.textContent = error.message || "Frage konnte nicht geladen werden.";
    ui.questionText.textContent = "Keine Frage verfuegbar.";
    ui.metaLine.textContent = "Kategorie: - | Schwierigkeit: -";
    ui.answers.innerHTML = "";
});

// Initialize the question page
async function initializeQuestionPage() {
    renderCurrentPlayer();
    registerEvents();
    const question = await loadCurrentQuestion();
    renderQuestion(question);
    startLocalTimer(Number(question.remainingSeconds || 30));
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

// load the current question from the backend API
async function loadCurrentQuestion() {
    return fetchJson(`${GAME_API_BASE}/current-question`);
}

// load the next question from the backend API
async function loadNextQuestion() {
    return postJson(`${GAME_API_BASE}/next-question`, {});
}

// show the question loaded from the backend
function renderQuestion(question) {
    answerLocked = false;

    // update the UI with the question details
    ui.progressTitle.textContent = `Frage ${question.questionIndex}/${question.totalQuestions}`;
    ui.questionText.textContent = question.questionText;
    ui.metaLine.textContent = `Kategorie: ${question.category} | Schwierigkeit: ${question.difficulty}`;
    ui.statusLine.textContent = "Waehle eine Antwort aus.";
    ui.answers.innerHTML = "";

    // create buttons for each answer and add click event listeners
    question.answers.forEach((answer, index) => {
        const button = document.createElement("button");
        button.type = "button";
        button.className = "answer-btn";
        button.innerHTML = `<span class="answer-key">${escapeHtml(answer.key || String.fromCharCode(65 + index))}</span><span>${escapeHtml(answer.text || "")}</span>`;
        button.addEventListener("click", () => {
            if (answerLocked) return;

            answerLocked = true;
            ui.answers.querySelectorAll(".answer-btn").forEach((item) => item.classList.remove("selected"));
            button.classList.add("selected");
            ui.statusLine.textContent = `Antwort ${escapeHtml(answer.key || String.fromCharCode(65 + index))} ausgewaehlt.`;
        });
        ui.answers.append(button);
    });
}

// start a local timer that counts down from the specified number of seconds
function startLocalTimer(seconds) {
    window.clearInterval(timerId); // clear any existing timer

    // initialize the remaining time and update the UI
    let remaining = seconds;
    ui.timer.textContent = String(remaining);

    // set up an interval to update the timer every second
    timerId = window.setInterval(async () => {
        remaining = Math.max(remaining - 1, 0);
        ui.timer.textContent = String(remaining);

        if (remaining > 0) return; // if time is still remaining, do nothing

        window.clearInterval(timerId); // clear the timer when time runs out
        ui.statusLine.textContent = "Naechste Frage wird geladen.";

        // load the next question and update the UI, handling any errors that occur
        try {
            const nextQuestion = await loadNextQuestion();
            renderQuestion(nextQuestion);
            startLocalTimer(Number(nextQuestion.remainingSeconds || DEFAULT_ANSWER_TIMEOUT));
        } catch (error) {
            ui.statusLine.textContent = error.message || "Naechste Frage konnte nicht geladen werden.";
        }
    }, 1000);
}
