import { buildTopic, formatScore, normalizeTopicPrefix, parseJsonPayload, qs } from "./util.js";

const urlParams = new URLSearchParams(window.location.search);
const controllerId = urlParams.get("id") || `web-${Math.random().toString(36).slice(2, 10)}`;
const initialPlayerId = urlParams.get("playerId") || "";
const initialPlayerName = urlParams.get("playerName") || "Not bound";

function resolveBrokerHost() {
    const raw = String(window.__ENV__?.MQTT_BROKER_URL || "").trim();
    if (!raw) {
        return window.location.hostname;
    }

    const sanitized = raw
        .replace(/^wss?:\/\//i, "")
        .replace(/\/+$/, "")
        .split(":")[0];

    // "mosquitto" is only resolvable inside Docker network, not from browser on host.
    if (sanitized === "mosquitto") {
        return window.location.hostname;
    }

    return sanitized || window.location.hostname;
}

// MQTT configuration
const MQTT_PORT = window.__ENV__?.MQTT_BROKER_PORT || "9001";
const MQTT_BROKER_HOST = resolveBrokerHost();
const MQTT_USERNAME = window.__ENV__?.MQTT_USERNAME || "";
const MQTT_PASSWORD = window.__ENV__?.MQTT_PASSWORD || "";
const MQTT_PREFIX = normalizeTopicPrefix(window.__ENV__?.MQTT_MESSAGE_PREFIX || "group-20/");
const MQTT_PROTOCOL = window.location.protocol === "https:" ? "wss" : "ws";
const MQTT_URL = `${MQTT_PROTOCOL}://${MQTT_BROKER_HOST}:${MQTT_PORT}`;

// UI elements
const ui = {
    controllerId: qs("#controllerId"),
    playerName: qs("#playerName"),
    playerScore: qs("#playerScore"),
    gameState: qs("#gameState"),
    readyState: qs("#readyState"),
    readyToggleButton: qs("#readyToggleButton"),
    timer: qs("#timer"),
    questionMeta: qs("#questionMeta"),
    questionText: qs("#questionText"),
    statusText: qs("#statusText"),
    answerButtons: Array.from(document.querySelectorAll(".answer-button")),
};

// Application state
const state = {
    mqttClient: null,
    controllerId,
    playerId: initialPlayerId,
    playerName: initialPlayerName,
    score: 0,
    sessionId: 0,
    totalQuestions: 0,
    currentQuestion: null,
    pendingResult: null,
    pendingEvaluation: false,
    queuedQuestion: null,
    questionStartedAt: 0,
    questionDeadlineAt: 0,
    timerId: null,
    secondsLeft: 30,
    hasAnsweredCurrentQuestion: false,
    ready: false,
    evaluatedQuestionIds: new Set(),
    subscribedPlayerId: "",
};

initializeController();

// Initialize the controller by rendering static data, connecting to MQTT, and setting up event handlers.
function initializeController() {
    renderStaticData();
    setWaitingState("Waiting for MQTT connection.");
    registerPageLifecycle();
    connectMqtt();
    bindAnswerButtons();
    bindReadyToggle();
}

// Render static data such as controller ID and initial player info.
function renderStaticData() {
    ui.controllerId.textContent = state.controllerId;
    ui.playerName.textContent = state.playerName;
    ui.playerScore.textContent = formatScore(state.score);
    ui.gameState.textContent = "WAITING";
    ui.timer.textContent = "30";
    renderReadyState();
}

// Connect to the MQTT broker and set up event handlers for connection, messages, and errors.
function connectMqtt() {
    if (!window.mqtt) {
        setErrorState("MQTT library is missing.");
        return;
    }

    const client = window.mqtt.connect(MQTT_URL, {
        username: MQTT_USERNAME,
        password: MQTT_PASSWORD,
        reconnectPeriod: 2000,
        clean: true,
        connectTimeout: 10_000,
    });

    state.mqttClient = client;

    client.on("connect", () => {
        subscribeToTopics();
        publishControllerRegister();
        setWaitingState("Connected. Waiting for the game to start.");
        updateReadyToggleAvailability();
    });

    client.on("reconnect", () => {
        ui.gameState.textContent = "RECONNECTING";
        setStatus("Reconnecting to MQTT broker...");
    });

    client.on("close", () => {
        ui.gameState.textContent = "OFFLINE";
        setStatus("MQTT connection closed.");
        updateReadyToggleAvailability();
    });

    client.on("error", (error) => {
        console.error("MQTT error", error);
        setErrorState("MQTT connection failed.");
    });

    client.on("message", (topic, payloadBuffer) => {
        const payload = parseJsonPayload(payloadBuffer);
        handleMqttMessage(topic, payload);
    });
}

// Subscribe to all relevant MQTT topics for game state and player updates.
function subscribeToTopics() {
    const topics = [
        topicGameState(),
        topicGameCountdown(),
        topicGameQuestion(),
        topicGameEnd(),
        topicControllerPing(state.controllerId),
        topicControllerMessage(state.controllerId),
    ];

    if (state.playerId) {
        topics.push(topicPlayerStatus(state.playerId));
        topics.push(topicPlayerResult(state.playerId));
        state.subscribedPlayerId = state.playerId;
    }

    state.mqttClient.subscribe(topics, { qos: 1 }, (error) => {
        if (error) {
            console.error("MQTT subscribe failed", error);
            setErrorState("Could not subscribe to MQTT topics.");
        }
    });
}

// Subscribe to player-specific topics when the player ID is received or updated.
function subscribeToPlayerTopics(playerId) {
    if (!playerId || playerId === state.subscribedPlayerId) {
        return;
    }

    const topics = [topicPlayerStatus(playerId), topicPlayerResult(playerId)];
    state.mqttClient.subscribe(topics, { qos: 1 }, (error) => {
        if (error) {
            console.error("Player topic subscribe failed", error);
            return;
        }

        state.subscribedPlayerId = playerId;
    });
}

// Handle incoming MQTT messages based on their topic and route them to the appropriate handler functions.
function handleMqttMessage(topic, payload) {
    if (topic === topicControllerPing(state.controllerId)) {
        publishControllerPong(payload);
        return;
    }

    if (topic === topicControllerMessage(state.controllerId)) {
        handleControllerMessage(payload);
        return;
    }

    if (topic === topicGameState()) {
        handleGameState(payload);
        return;
    }

    if (topic === topicGameCountdown()) {
        handleCountdown(payload);
        return;
    }

    if (topic === topicGameQuestion()) {
        handleQuestion(payload);
        return;
    }

    if (topic === topicGameEnd()) {
        handleGameEnd(payload);
        return;
    }

    if (state.playerId && topic === topicPlayerStatus(state.playerId)) {
        handlePlayerStatus(payload);
        return;
    }

    if (state.playerId && topic === topicPlayerResult(state.playerId)) {
        handlePlayerResult(payload);
    }
}

// Handle game state updates such as lobby, countdown, question, evaluation, and end states, and update the UI.
function handleGameState(payload) {
    const gameState = String(payload.state || "WAITING").toUpperCase();
    ui.gameState.textContent = gameState;
    state.sessionId = Number(payload.sessionId || state.sessionId || 0);
    state.totalQuestions = Number(payload.totalQuestions || state.totalQuestions || 0);

    if (gameState === "LOBBY") {
        stopQuestionTimer();
        resetQuestionButtons();
        setWaitingState("Waiting for the game to start.");
        return;
    }

    if (gameState === "COUNTDOWN") {
        stopQuestionTimer();
        disableAnswerButtons();
        setStatus("Game starts soon.");
        return;
    }

    if (gameState === "EVALUATION") {
        if (state.currentQuestion && state.secondsLeft > 0) {
            state.pendingEvaluation = true;
            return;
        }

        stopQuestionTimer();
        ui.timer.textContent = "0";
        disableAnswerButtons();
        if (state.pendingResult) {
            applyPendingResult();
        } else if (!state.hasAnsweredCurrentQuestion && state.currentQuestion) {
            markTimeoutFeedback();
        }
        return;
    }

    if (gameState === "END") {
        stopQuestionTimer();
        setStatus("Game finished. Loading results...");
    }
}

// Handle countdown updates before the game starts and update the timer and status accordingly.
function handleCountdown(payload) {
    const secondsLeft = Number(payload.secondsLeft || 0);
    ui.gameState.textContent = "COUNTDOWN";
    ui.timer.textContent = String(Math.max(secondsLeft, 0));
    setStatus(`Game starts in ${secondsLeft} second${secondsLeft === 1 ? "" : "s"}.`);
}

// Handle new question payloads, update the current question state, and render the question and answer options on the UI.
function handleQuestion(payload) {
    if (state.currentQuestion && state.secondsLeft > 0) {
        state.queuedQuestion = payload;
        return;
    }

    state.currentQuestion = payload;
    state.pendingResult = null;
    state.pendingEvaluation = false;
    state.queuedQuestion = null;
    state.sessionId = Number(payload.sessionId || state.sessionId || 0);
    state.totalQuestions = Number(payload.totalQuestions || state.totalQuestions || 0);
    state.questionStartedAt = Date.now();
    state.questionDeadlineAt = Number(payload.questionEndsAt || 0) || (state.questionStartedAt + (Number(payload.remainingSeconds || 30) * 1000));
    state.secondsLeft = Number(payload.remainingSeconds || 30);
    state.hasAnsweredCurrentQuestion = false;

    ui.gameState.textContent = "QUESTION";
    ui.questionMeta.textContent = `Question ${Number(payload.questionIndex || 0)}/${Number(payload.totalQuestions || 0)} | Category: ${payload.category || "-"} | Difficulty: ${payload.difficulty || "-"}`;
    ui.questionText.textContent = payload.questionText || "No active question.";
    setStatus("Choose one answer.");
    renderAnswerOptions(Array.isArray(payload.answers) ? payload.answers : []);
    startQuestionTimer(state.secondsLeft);
}

// Handle player status updates such as player ID, name, score, and disconnection status, and update the UI.
function handlePlayerStatus(payload) {
    if (payload.playerId) {
        state.playerId = String(payload.playerId);
        subscribeToPlayerTopics(state.playerId);
        updateReadyToggleAvailability();
    }

    if (payload.username) {
        state.playerName = String(payload.username);
        ui.playerName.textContent = state.playerName;
    }

    if (typeof payload.score === "number") {
        state.score = Number(payload.score || 0);
        ui.playerScore.textContent = formatScore(state.score);
    }

    if (payload.disconnected) {
        setErrorState("Controller is disconnected.");
    }

    if (typeof payload.ready === "boolean") {
        state.ready = payload.ready;
        renderReadyState();
    }
}

// Handle the result of the player's answer after evaluation.
function handlePlayerResult(payload) { state.pendingResult = payload; }

function handleControllerMessage(payload) {
    const level = String(payload.level || "").toLowerCase();
    const message = String(payload.message || "").trim();
    if (!message) {
        return;
    }

    if (level === "error" || level === "warn") {
        setErrorState(message);
        return;
    }

    setStatus(message);
}

// End the game and redirect to the results page with the session ID as a query parameter.
function handleGameEnd(payload) {
    stopQuestionTimer();
    const sessionId = Number(payload.sessionId || state.sessionId || 0);
    if (!sessionId) {
        setErrorState("Game ended without a session id.");
        return;
    }

    const resultsUrl = new URL(`http://${window.location.hostname}/pages/results.html`);
    resultsUrl.searchParams.set("sessionId", String(sessionId));
    window.location.href = resultsUrl.toString();
}

// Bind click event listeners to the answer buttons to submit the selected answer when clicked.
function bindAnswerButtons() {
    for (const button of ui.answerButtons) {
        button.addEventListener("click", () => submitAnswer(button.dataset.option || ""));
    }
}

function bindReadyToggle() {
    if (!ui.readyToggleButton) {
        return;
    }

    ui.readyToggleButton.addEventListener("click", () => toggleReady());
    updateReadyToggleAvailability();
}

function toggleReady() {
    if (!state.playerId) {
        setErrorState("No player is currently bound.");
        return;
    }

    const nextReady = !state.ready;
    publishPlayerReady(nextReady);
}

function publishPlayerReady(ready) {
    if (!state.mqttClient || !state.playerId) {
        return;
    }

    const payload = JSON.stringify({
        ready,
        controllerId: state.controllerId,
    });

    state.mqttClient.publish(topicPlayerReady(state.playerId), payload, { qos: 1 }, (error) => {
        if (error) {
            console.error("MQTT ready publish failed", error);
            setErrorState("Ready status could not be sent.");
            return;
        }

        state.ready = ready;
        renderReadyState();
        setStatus(ready ? "You are ready." : "You are not ready.");
    });
}

// Submit the selected answer to the backend via MQTT, including the response time
function submitAnswer(selectedOption) {
    if (!state.mqttClient || !state.currentQuestion || !state.playerId || state.hasAnsweredCurrentQuestion) {
        return;
    }

    const responseTimeMs = Math.max(Date.now() - state.questionStartedAt, 0);
    const payload = {
        questionId: Number(state.currentQuestion.questionId || 0),
        selectedOption,
        responseTimeMs,
    };

    state.hasAnsweredCurrentQuestion = true;
    markSelectedAnswer(selectedOption);
    disableAnswerButtons();
    setStatus("Answer submitted. Waiting for result...");

    state.mqttClient.publish(
        topicPlayerAnswer(state.playerId),
        JSON.stringify(payload),
        { qos: 1 },
        (error) => {
            if (error) {
                console.error("MQTT answer publish failed", error);
                state.hasAnsweredCurrentQuestion = false;
                enableAnswerButtons();
                setErrorState("Answer could not be sent.");
            }
        }
    );
}

// Publish a registration message to the backend to let it know this controller is active and ready to receive messages.
function publishControllerRegister() {
    const payload = JSON.stringify({ controllerType: "WEB" });
    state.mqttClient.publish(topicControllerRegister(state.controllerId), payload, { qos: 1 }, (error) => {
        if (error) {
            console.error("MQTT register publish failed", error);
            setErrorState("Controller registration failed.");
        }
    });
}

// Publish a pong response to the backend when it pings the controller to check if it's still active.
function publishControllerPong(payload) {
    const response = {
        requestId: payload.requestId || "",
        kind: payload.kind || "heartbeat",
        ts: Date.now(),
    };

    state.mqttClient.publish(topicControllerPong(state.controllerId), JSON.stringify(response), { qos: 0 });
}

// Publish an explicit disconnect so the backend can unbind the player and remove them from active sessions.
function publishControllerDisconnect() {
    if (!state.mqttClient || !state.controllerId) {
        return;
    }

    const payload = JSON.stringify({ ts: Date.now() });
    state.mqttClient.publish(topicControllerDisconnect(state.controllerId), payload, { qos: 1 });
}

// Render the answer options on the UI based on the current question's answers, and enable the buttons for interaction.
function renderAnswerOptions(answers) {
    const answersByKey = new Map(
        answers.map((answer) => [String(answer.key || "").toUpperCase(), String(answer.text || "")])
    );

    for (const button of ui.answerButtons) {
        const optionKey = String(button.dataset.option || "").toUpperCase();
        const answerText = button.querySelector(".answer-text");

        button.disabled = false;
        button.classList.remove("is-selected", "is-correct", "is-wrong", "is-timeout");
        if (answerText) {
            answerText.textContent = answersByKey.get(optionKey) || `Option ${optionKey}`;
        }
    }
}

// Render feedback for the player's answer after evaluation
function renderAnswerFeedback(payload) {
    const selectedOption = String(payload.selectedOption || "").toUpperCase();
    const correctOption = String(payload.correctOption || "").toUpperCase();
    const wasCorrect = Boolean(payload.correct);

    for (const button of ui.answerButtons) {
        const optionKey = String(button.dataset.option || "").toUpperCase();
        button.classList.remove("is-selected", "is-wrong", "is-correct", "is-timeout");

        if (optionKey === correctOption) {
            button.classList.add("is-correct");
            continue;
        }

        if (optionKey === selectedOption && !wasCorrect) {
            button.classList.add("is-wrong");
        }
    }

    if (wasCorrect) {
        setStatus(`Correct. +${formatScore(payload.points || 0)} points`, "correct");
    } else if (selectedOption) {
        setStatus(`Wrong. Correct answer: ${correctOption}`, "wrong");
    } else {
        setStatus("Time is over.");
    }
}

// Apply the pending result of the player's answer after evaluation, update the score, and render feedback on the UI.
function applyPendingResult() {
    const payload = state.pendingResult;
    if (!payload) {
        return;
    }

    const questionId = Number(payload.questionId || 0);
    if (questionId && !state.evaluatedQuestionIds.has(questionId)) {
        state.score += Number(payload.points || 0);
        state.evaluatedQuestionIds.add(questionId);
        ui.playerScore.textContent = formatScore(state.score);
    }

    renderAnswerFeedback(payload);
    state.pendingResult = null;
}

// Mark the answer buttons with a timeout class.
function markTimeoutFeedback() {
    for (const button of ui.answerButtons) {
        button.classList.add("is-timeout");
    }
    setStatus("Time is over.");
}

// Mark the selected answer button with a selected class, and unmark any previously selected button.
function markSelectedAnswer(selectedOption) {
    for (const button of ui.answerButtons) {
        const optionKey = String(button.dataset.option || "").toUpperCase();
        button.classList.toggle("is-selected", optionKey === selectedOption);
    }
}

// Start the question timer, update the UI every second, and handle timeout when the timer reaches zero.
function startQuestionTimer(seconds) {
    stopQuestionTimer();
    state.secondsLeft = Math.max(Number(seconds || 30), 0);
    ui.timer.textContent = String(state.secondsLeft);

    state.timerId = window.setInterval(() => {
        const remainingMs = Math.max(state.questionDeadlineAt - Date.now(), 0);
        state.secondsLeft = Math.ceil(remainingMs / 1000);
        ui.timer.textContent = String(state.secondsLeft);

        if (state.secondsLeft === 0) {
            stopQuestionTimer();
            disableAnswerButtons();
            if (state.pendingResult) {
                applyPendingResult();
            } else if (!state.hasAnsweredCurrentQuestion) {
                markTimeoutFeedback();
            }

            state.pendingEvaluation = false;
            ui.gameState.textContent = "EVALUATION";
            loadQueuedQuestionIfNeeded();
        }
    }, 200);
}

// Stop the question timer and clear the interval
function stopQuestionTimer() {
    if (state.timerId !== null) {
        window.clearInterval(state.timerId);
        state.timerId = null;
    }
}

// Load a queued question if it exists
function loadQueuedQuestionIfNeeded() {
    if (!state.queuedQuestion) {
        return;
    }

    const nextQuestion = state.queuedQuestion;
    state.queuedQuestion = null;
    handleQuestion(nextQuestion);
}

// Reset the state of the answer buttons to their default state when a new question is loaded
function resetQuestionButtons() {
    for (const button of ui.answerButtons) {
        button.disabled = true;
        button.classList.remove("is-selected", "is-correct", "is-wrong", "is-timeout");
    }
}

// Disable the answer buttons to prevent interaction when there is no active question or during evaluation.
function disableAnswerButtons() {
    for (const button of ui.answerButtons) {
        button.disabled = true;
    }
}

// Enable the answer buttons for interaction when a new question is loaded and the player can submit answers.
function enableAnswerButtons() {
    for (const button of ui.answerButtons) {
        button.disabled = false;
    }
}

function updateReadyToggleAvailability() {
    if (!ui.readyToggleButton) {
        return;
    }

    const hasClient = Boolean(state.mqttClient && state.mqttClient.connected);
    ui.readyToggleButton.disabled = !hasClient || !state.playerId;
}

function renderReadyState() {
    if (ui.readyState) {
        ui.readyState.textContent = state.ready ? "READY" : "NOT READY";
    }

    if (!ui.readyToggleButton) {
        return;
    }

    ui.readyToggleButton.textContent = state.ready ? "Set Not Ready" : "Set Ready";
    ui.readyToggleButton.classList.toggle("is-ready", state.ready);
}

// Set the UI to a waiting state with a specific message, and reset question-related UI elements.
function setWaitingState(message) {
    ui.questionMeta.textContent = "No active question";
    ui.questionText.textContent = "Open this page, bind the controller in the frontend, and wait for the game to start.";
    ui.timer.textContent = "30";
    resetQuestionButtons();
    setStatus(message);
    updateReadyToggleAvailability();
}

// Set the status message displayed to the player in the UI.
function setStatus(message, tone = "") {
    ui.statusText.textContent = message;
    ui.statusText.classList.remove("is-correct", "is-wrong");
    if (tone === "correct") {
        ui.statusText.classList.add("is-correct");
    } else if (tone === "wrong") {
        ui.statusText.classList.add("is-wrong");
    }
}

// Set the UI to an error state with a specific message, and disable interactions.
function setErrorState(message) {
    ui.gameState.textContent = "ERROR";
    setStatus(message);
    updateReadyToggleAvailability();
}

// When the page closes, behave like a logout on the gameplay side:
// notify the backend, unbind the controller and remove the player from active sessions.
function registerPageLifecycle() {
    const handlePageExit = () => {
        publishControllerDisconnect();
    };

    window.addEventListener("pagehide", handlePageExit);
    window.addEventListener("beforeunload", handlePageExit);
}

// This topic is used by the controller to register itself with the backend when it connects to MQTT.
function topicControllerRegister(id) { return buildTopic(MQTT_PREFIX, "controller", encodeURIComponent(id), "register"); }

// This topic is used by the backend to ping the controller to check if it's still active.
function topicControllerPing(id) { return buildTopic(MQTT_PREFIX, "controller", encodeURIComponent(id), "ping"); }

// This topic is used by the backend to check if the controller is still active.
function topicControllerPong(id) { return buildTopic(MQTT_PREFIX, "controller", encodeURIComponent(id), "pong"); }

// This topic is used by the controller to tell the backend that the page was closed.
function topicControllerDisconnect(id) { return buildTopic(MQTT_PREFIX, "controller", encodeURIComponent(id), "disconnect"); }

// This topic is used by the backend to push small controller-local messages.
function topicControllerMessage(id) { return buildTopic(MQTT_PREFIX, "controller", encodeURIComponent(id), "message"); }

// This topic is used by the backend to send updates about the player's status to the frontend
function topicPlayerStatus(playerId) { return buildTopic(MQTT_PREFIX, "player", playerId, "status"); }

// This topic is used by the controller to toggle ready/not-ready.
function topicPlayerReady(playerId) { return buildTopic(MQTT_PREFIX, "player", playerId, "ready"); }

// This topic is used by the frontend to send the player's answer to the backend
function topicPlayerAnswer(playerId) { return buildTopic(MQTT_PREFIX, "player", playerId, "answer"); }

// This topic is used by the backend to send the result of the player's answer after evaluation
function topicPlayerResult(playerId) { return buildTopic(MQTT_PREFIX, "player", playerId, "result"); }

// Game state topics
function topicGameState() { return buildTopic(MQTT_PREFIX, "game", "state"); }

// Countdown topic before game starts
function topicGameCountdown() { return buildTopic(MQTT_PREFIX, "game", "countdown"); }

// New question topic
function topicGameQuestion() { return buildTopic(MQTT_PREFIX, "game", "question"); }

// Game end topic
function topicGameEnd() { return buildTopic(MQTT_PREFIX, "game", "end"); }
