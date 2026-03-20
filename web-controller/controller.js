import { escapeHtml, fetchJson, postJson, qs } from "./util.js";

// set Game API base path and constants
const GAME_API_BASE = "/api/game";
const ANSWER_TIME_SECONDS = 30;
const RESULT_TIME_MS = 1000;
const QUESTION_RETRY_MS = 1000;

// Extract the player ID and name from the query parameters for this controller instance
const urlParams = new URLSearchParams(window.location.search);
const playerId = Number(urlParams.get("playerId") || "0");

// Local state variables to track the current question, selection, timers, and score.
let currentQuestion = null;
let selectedKey = null;
let questionStartMs = 0;
let selectedResponseTimeMs = null;
let questionTimer = null;
let resultTimer = null;
let waitingTimer = null;
let isLocked = false;
let totalScore = 0;

// Cache references to all relevant UI elements for later updates.
const ui = {
    controllerId: qs("#controllerId"),
    playerName: qs("#playerName"),
    playerScore: qs("#playerScore"),
    gameState: qs("#gameState"),
    timer: qs("#timer"),
    questionMeta: qs("#questionMeta"),
    questionText: qs("#questionText"),
    statusText: qs("#statusText"),
    answerButtons: Array.from(document.querySelectorAll(".answer-button")),
};

// Initialize the controller page and immediately wait for the first question.
initializePage().catch(showLoadError);


async function initializePage() {
    showHeaderData();
    ui.gameState.textContent = "WAITING";
    ui.timer.textContent = String(ANSWER_TIME_SECONDS);

    await waitForQuestion();
}

// The header data is static for the whole session, so it can be set once at the beginning.
function showHeaderData() {
    // The web controller on port 81 cannot rely on port 80 localStorage,
    // so the binding data is passed via query parameters.
    const playerName = urlParams.get("playerName") || "Spieler";
    const controllerId = urlParams.get("id") || "web-controller";

    ui.playerName.textContent = playerName;
    ui.controllerId.textContent = controllerId;
    totalScore = 0;
    ui.playerScore.textContent = formatPoints(totalScore);
}

async function waitForQuestion() {
    // Keep polling until the game has actually produced the first active question.
    clearAsyncState();
    setWaitingState("Warte auf die erste Frage...");

    try {
        const question = await fetchJson(`${GAME_API_BASE}/current-question`);
        renderQuestion(question);
    } catch (_error) {
        waitingTimer = window.setTimeout(waitForQuestion, QUESTION_RETRY_MS);
    }
}

function showLoadError(error) {
    // in case the initial question load or any subsequent one fails,
    // show an error and keep retrying until it succeeds or the game finishes.
    setWaitingState(error.message || "Frage konnte nicht geladen werden.");
}

function setWaitingState(message) {
    // Reset the controller while no active question exists yet.
    ui.gameState.textContent = "WAITING";
    ui.timer.textContent = String(ANSWER_TIME_SECONDS);
    ui.questionMeta.textContent = "No active question";
    ui.questionText.textContent = "Warte auf Spielstart...";
    setStatusMessage(message);
    ui.answerButtons.forEach((button) => {
        button.disabled = true;
        button.classList.remove("is-selected", "is-correct", "is-wrong");
        const text = button.querySelector(".answer-text");
        if (text) {
            text.textContent = `Option ${button.dataset.option || ""}`;
        }
    });
}

function renderQuestion(question) {
    // A new question always resets the local selection and timer state.
    currentQuestion = question;
    selectedKey = null;
    selectedResponseTimeMs = null;
    isLocked = false;
    questionStartMs = Date.now();

    clearAsyncState();

    ui.gameState.textContent = "QUESTION";
    ui.timer.textContent = String(Number(question.remainingSeconds || ANSWER_TIME_SECONDS));
    ui.questionMeta.textContent = `Frage ${question.questionIndex}/${question.totalQuestions} | Kategorie: ${question.category} | Schwierigkeit: ${question.difficulty}`;
    ui.questionText.textContent = question.questionText;
    setStatusMessage("Waehle eine Antwort auf deinem Controller aus.");

    ui.answerButtons.forEach((button, index) => {
        const answer = question.answers[index];
        const key = answer?.key || button.dataset.option || String.fromCharCode(65 + index);
        const text = button.querySelector(".answer-text");

        button.dataset.key = key;
        button.disabled = false;
        button.classList.remove("is-selected", "is-correct", "is-wrong");
        if (text) {
            text.textContent = answer?.text || `Option ${key}`;
        }

        button.onclick = () => selectAnswer(button, key);
    });

    startQuestionTimer(Number(question.remainingSeconds || ANSWER_TIME_SECONDS));
}

// Select an answer for the current question and submit it
function selectAnswer(button, key) {
    if (isLocked) return;

    selectedKey = key;
    // Store the click time now so scoring uses the actual reaction time,
    // not the moment when the countdown reaches zero.
    selectedResponseTimeMs = Math.min(Date.now() - questionStartMs, ANSWER_TIME_SECONDS * 1000);
    isLocked = true;

    ui.answerButtons.forEach((item) => {
        item.disabled = true;
        item.classList.remove("is-selected");
    });

    button.classList.add("is-selected");
    setStatusMessage(`Antwort ${escapeHtml(key)} ausgewaehlt. Warte auf die Auswertung.`);
}

function startQuestionTimer(seconds) {
    // The timer drives the end of the answering phase for the current question.
    let remaining = seconds;
    ui.timer.textContent = String(remaining);

    questionTimer = window.setInterval(async () => {
        remaining = Math.max(remaining - 1, 0);
        ui.timer.textContent = String(remaining);

        if (remaining > 0) {
            return;
        }

        window.clearInterval(questionTimer);
        questionTimer = null;
        isLocked = true;

        try {
            const result = await submitAnswer();
            renderResult(result);
        } catch (error) {
            setStatusMessage(error.message || "Antwort konnte nicht bewertet werden.");
        }
    }, 1000);
}

async function submitAnswer() {
    // If the player did not click anything, submit the full timeout window.
    const measuredResponseTimeMs = selectedResponseTimeMs == null
        ? ANSWER_TIME_SECONDS * 1000
        : selectedResponseTimeMs;

    return postJson(`${GAME_API_BASE}/answer`, {
        userId: playerId,
        questionId: currentQuestion?.questionId,
        selectedOption: selectedKey,
        responseTimeMs: measuredResponseTimeMs,
    });
}

function renderResult(result) {
    // Mark the correct answer and, if applicable, the wrong selected one.
    ui.answerButtons.forEach((button) => {
        const key = button.dataset.key;
        button.disabled = true;

        if (key === result.correctOption) {
            button.classList.add("is-correct");
        } else if (result.selectedOption && key === result.selectedOption) {
            button.classList.add("is-wrong");
        }
    });

    if (result.correct) {
        // Keep the visible score as the running total across the round.
        totalScore += Number(result.points || 0);
        ui.playerScore.textContent = formatPoints(totalScore);
        setStatusMessage(`Richtig. +${result.points} Punkte.`, "correct");
    } else if (result.selectedOption) {
        setStatusMessage(`Falsch. Richtige Antwort: ${result.correctOption}.`, "wrong");
    } else {
        setStatusMessage(`Zeit abgelaufen. Richtige Antwort: ${result.correctOption}.`, "wrong");
    }

    if (isLastQuestion()) {
        resultTimer = window.setTimeout(finishGame, RESULT_TIME_MS);
        return;
    }

    // Show the result briefly before moving on to the next question.
    resultTimer = window.setTimeout(loadNextQuestion, RESULT_TIME_MS);
}

async function loadNextQuestion() {
    ui.gameState.textContent = "LOADING";
    setStatusMessage("Naechste Frage wird geladen.");

    try {
        const nextQuestion = await postJson(`${GAME_API_BASE}/next-question`, {});
        renderQuestion(nextQuestion);
    } catch (error) {
        const message = String(error?.message || "");
        // Some sessions end with no next active question available anymore.
        // In that case finish the round instead of leaving the controller stuck.
        if (message.includes("Keine aktive Frage gefunden")) {
            finishGame();
            return;
        }

        setStatusMessage(message || "Naechste Frage konnte nicht geladen werden.");
    }
}

// The game is over when the current question .
function isLastQuestion() {
    return Boolean(currentQuestion && currentQuestion.questionIndex >= currentQuestion.totalQuestions);
}

async function finishGame() {
    // Finish the current round and redirect to the shared results page on port 80.
    ui.gameState.textContent = "FINISHED";
    setStatusMessage("Spiel wird beendet.");

    try {
        const result = await postJson(`${GAME_API_BASE}/finish`, {
            sessionId: currentQuestion?.sessionId,
        });
        const sessionId = String(result.sessionId || currentQuestion?.sessionId || "");
        window.location.href = `http://${window.location.hostname}/public/results.html?sessionId=${encodeURIComponent(sessionId)}`;
    } catch (error) {
        setStatusMessage(error.message || "Spiel konnte nicht beendet werden.");
    }
}

// Clear all pending timers before entering a new controller state.
function clearAsyncState() {
    window.clearInterval(questionTimer);
    window.clearTimeout(resultTimer);
    window.clearTimeout(waitingTimer);
    questionTimer = null;
    resultTimer = null;
    waitingTimer = null;
}

// Set a status message below the question
function setStatusMessage(message, type = "") {
    ui.statusText.textContent = message;
    ui.statusText.classList.remove("is-correct", "is-wrong");

    if (type === "correct") {
        ui.statusText.classList.add("is-correct");
    } else if (type === "wrong") {
        ui.statusText.classList.add("is-wrong");
    }
}

// Format points to always show two decimals
function formatPoints(points) {
    return Number(points || 0).toFixed(2);
}
