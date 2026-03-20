import { API_BASE, qs, readStorage, writeStorage, escapeHtml, fetchJson, postJson } from "./util.js";

const GAME_API_BASE = `${API_BASE}/game`;
// Each question stays open for 30 seconds
const ANSWER_TIME_SECONDS = 30;
// After the result is visible, wait 3 seconds before loading the next question
const RESULT_TIME_MS = 3000;

// Holds the current question returned by the backend
let currentQuestion = null;
// Stores the selected answer key
let selectedKey = null;
// Stores the timestamp when the question was rendered
let questionStartMs = 0;
// Stores the measured answer time when the player clicked an option
let selectedResponseTimeMs = null;
// Interval ID for the visible question countdown
let questionTimer = null;
// Timeout ID for the delayed jump to the next question
let resultTimer = null;
// Prevents multiple selections or repeated handling
let isLocked = false;
// Stores the server evaluation once the selected answer was submitted
let submittedResult = null;
// Tracks the in-flight submit request for the selected answer
let answerSubmissionPromise = null;

// DOM elements for easy access and manipulation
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

// Start the page immediately and show a fallback message if loading fails
initializePage().catch(showLoadError);

// Initial page setup:
// - show the player name
// - wire the back button
// - load the first question from the backend
async function initializePage() {
    showPlayerName();
    ui.backButton.addEventListener("click", () => {
        window.location.href = "../pages/lobby.html";
    });

    const question = await fetchJson(`${GAME_API_BASE}/current-question`);
    renderQuestion(question);
}

// Show the locally stored player name in the top bar
function showPlayerName() {
    const playerName = readStorage("lobby.playerName") || "Spieler";
    ui.meName.innerHTML = `<b>${escapeHtml(playerName)}</b>`;
}

// Show a fallback UI when no question can be loaded
function showLoadError(error) {
    ui.statusLine.textContent = error.message || "Frage konnte nicht geladen werden.";
    ui.questionText.textContent = "Keine Frage verfuegbar.";
    ui.metaLine.textContent = "Kategorie: - | Schwierigkeit: -";
    ui.answers.innerHTML = "";
}

// A new question resets the local selection and starts a fresh 30 second timer
function renderQuestion(question) {
    currentQuestion = question;
    selectedKey = null;
    selectedResponseTimeMs = null;
    submittedResult = null;
    answerSubmissionPromise = null;
    isLocked = false;
    questionStartMs = Date.now();

    window.clearInterval(questionTimer);
    window.clearTimeout(resultTimer);

    ui.progressTitle.textContent = `Frage ${question.questionIndex}/${question.totalQuestions}`;
    ui.questionText.textContent = question.questionText;
    ui.metaLine.textContent = `Kategorie: ${question.category} | Schwierigkeit: ${question.difficulty}`;
    ui.statusLine.textContent = "Waehle eine Antwort aus.";
    ui.answers.innerHTML = "";

    question.answers.forEach((answer, index) => {
        const key = answer.key || String.fromCharCode(65 + index);
        const button = document.createElement("button");
        button.type = "button";
        button.className = "answer-btn";
        button.dataset.key = key;
        button.innerHTML = `<span class="answer-key">${escapeHtml(key)}</span><span>${escapeHtml(answer.text || "")}</span>`;
        button.addEventListener("click", () => selectAnswer(button, key));
        ui.answers.append(button);
    });

    startQuestionTimer(Number(question.remainingSeconds || ANSWER_TIME_SECONDS));
}

// The player may choose exactly one answer before the timer ends
async function selectAnswer(button, key) {
    if (isLocked) {
        return;
    }

    selectedKey = key;
    // The score depends on the click time, not on when the timer reaches zero.
    selectedResponseTimeMs = Math.min(Date.now() - questionStartMs, ANSWER_TIME_SECONDS * 1000);
    isLocked = true;

    ui.answers.querySelectorAll(".answer-btn").forEach((item) => {
        item.disabled = true;
        item.classList.remove("selected");
    });

    button.classList.add("selected");
    ui.statusLine.textContent = `Antwort ${escapeHtml(key)} ausgewaehlt. Warte auf die Auswertung.`;

    answerSubmissionPromise = submitAnswer()
        .then((result) => {
            submittedResult = result;
            return result;
        })
        .catch((error) => {
            isLocked = false;
            ui.answers.querySelectorAll(".answer-btn").forEach((item) => {
                item.disabled = false;
            });
            button.classList.add("selected");
            ui.statusLine.textContent = error.message || "Antwort konnte nicht gesendet werden.";
            throw error;
        });

    try {
        await answerSubmissionPromise;
    } catch {
        // Error state is already reflected in the UI above.
    }
}

// Count down once per second
function startQuestionTimer(seconds) {
    let remaining = seconds;
    ui.timer.textContent = String(remaining);

    questionTimer = window.setInterval(async () => {
        remaining = Math.max(remaining - 1, 0);
        ui.timer.textContent = String(remaining);

        if (remaining > 0) {
            return;
        }

        window.clearInterval(questionTimer);
        isLocked = true;

        try {
            const result = answerSubmissionPromise
                ? await answerSubmissionPromise
                : await submitAnswer();
            renderResult(result);
        } catch (error) {
            ui.statusLine.textContent = error.message || "Antwort konnte nicht bewertet werden.";
        }
    }, 1000);
}

// The backend decides whether the answer was correct and how many points it gives.
async function submitAnswer() {
    const measuredResponseTimeMs = selectedResponseTimeMs == null
        ? ANSWER_TIME_SECONDS * 1000
        : selectedResponseTimeMs;

    return postJson(`${GAME_API_BASE}/answer`, {
        userId: Number(readStorage("lobby.playerId")),
        questionId: currentQuestion?.questionId,
        selectedOption: selectedKey,
        responseTimeMs: measuredResponseTimeMs,
    });
}

// The correct answer is always shown in green after the timer ends.
// If the player selected a wrong answer, that button becomes red.
function renderResult(result) {
    ui.answers.querySelectorAll(".answer-btn").forEach((button) => {
        const key = button.dataset.key;
        button.disabled = true;

        if (key === result.correctOption) {
            button.classList.add("correct");
        } else if (result.selectedOption && key === result.selectedOption) {
            button.classList.add("wrong");
        }
    });

    if (result.correct) {
        ui.statusLine.textContent = `Richtig. +${result.points} Punkte.`;
    } else if (result.selectedOption) {
        ui.statusLine.textContent = `Falsch. Richtige Antwort: ${result.correctOption}.`;
    } else {
        ui.statusLine.textContent = `Zeit abgelaufen. Richtige Antwort: ${result.correctOption}.`;
    }

    if (isLastQuestion()) {
        resultTimer = window.setTimeout(finishGame, RESULT_TIME_MS);
        return;
    }

    resultTimer = window.setTimeout(loadNextQuestion, RESULT_TIME_MS);
}

// Load the next question after the short evaluation phase.
async function loadNextQuestion() {
    ui.statusLine.textContent = "Naechste Frage wird geladen.";

    try {
        const nextQuestion = await postJson(`${GAME_API_BASE}/next-question`, {});
        renderQuestion(nextQuestion);
    } catch (error) {
        ui.statusLine.textContent = error.message || "Naechste Frage konnte nicht geladen werden.";
    }
}

// The last question ends the session instead of requesting a non-existing next question
function isLastQuestion() {
    return Boolean(currentQuestion && currentQuestion.questionIndex >= currentQuestion.totalQuestions);
}

// Tell the backend that the current game is finished and stop on the result screen
async function finishGame() {
    ui.statusLine.textContent = "Spiel wird beendet.";

    try {
        const result = await postJson(`${GAME_API_BASE}/finish`, {
            sessionId: currentQuestion?.sessionId,
        });
        writeStorage("game.lastSessionId", String(result.sessionId || currentQuestion?.sessionId || ""));
        ui.statusLine.textContent = result.message || "Spiel beendet.";
        window.location.href = "../pages/results.html";
    } catch (error) {
        ui.statusLine.textContent = error.message || "Spiel konnte nicht beendet werden.";
    }
}
