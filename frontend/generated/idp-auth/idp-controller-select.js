import { TOKEN_STORAGE_KEY } from "./idp-config.js";
import { clearMyRfid, fetchMe, setMyRfid } from "./idp-client.js";
const gameApiBase = `${window.location.origin}/api`.replace(/\/+$/, "");
const SESSION_WEB_CONTROLLER_ID_KEY = "web_controller_id";
const SESSION_BOUND_CONTROLLER_ID_KEY = "bound_controller_id";
const SESSION_BOUND_CONTROLLER_TYPE_KEY = "bound_controller_type";
const profileUsername = document.getElementById("profileUsername");
const controllerErrorBox = document.getElementById("controllerError");
const controllerSuccessBox = document.getElementById("controllerSuccess");
const loadingState = document.getElementById("loadingState");
const emptyState = document.getElementById("emptyState");
const controllersList = document.getElementById("controllersList");
const selectedControllerText = document.getElementById("selectedControllerText");
const joinStatusText = document.getElementById("joinStatusText");
const bindControllerButton = document.getElementById("bindControllerButton");
const releaseControllerButton = document.getElementById("releaseControllerButton");
const refreshControllersButton = document.getElementById("refreshControllersButton");
const continueToLobbyButton = document.getElementById("continueToLobbyButton");
const rfidForm = document.getElementById("rfidForm");
const rfidInput = document.getElementById("rfidTag");
const currentRfid = document.getElementById("currentRfid");
const saveRfidButton = document.getElementById("saveRfidButton");
const clearRfidButton = document.getElementById("clearRfidButton");
const rfidErrorBox = document.getElementById("rfidError");
const rfidSuccessBox = document.getElementById("rfidSuccess");
const token = sessionStorage.getItem(TOKEN_STORAGE_KEY);
const defaultBindButtonHtml = bindControllerButton?.innerHTML ?? "Controller binden";
const defaultReleaseButtonHtml = releaseControllerButton?.innerHTML ?? "Controller freigeben";
let me = null;
let selectedController = null;
let availableControllers = [];
let localWebControllerId = "";
let bindingCompleted = false;
function redirectToLogin() {
    window.location.href = "./login.html";
}
function redirectToLobby() {
    window.location.href = "../public/lobby.html";
}
function shouldRedirectToLogin(errorMessage) {
    const normalized = errorMessage.toLowerCase();
    return normalized.includes("sitzung abgelaufen") || normalized.includes("ungueltig");
}
function normalizeRfidTag(value) {
    const compact = value
        .trim()
        .toUpperCase()
        .replace(/[\s:-]+/g, "");
    if (compact.length === 0) {
        return "";
    }
    return compact.match(/.{1,2}/g)?.join(" ") ?? compact;
}
function setAlert(errorTarget, successTarget, type, message) {
    if (!errorTarget || !successTarget) {
        return;
    }
    if (type === "error") {
        successTarget.classList.add("d-none");
        successTarget.textContent = "";
        errorTarget.textContent = message;
        errorTarget.classList.remove("d-none");
        return;
    }
    errorTarget.classList.add("d-none");
    errorTarget.textContent = "";
    successTarget.textContent = message;
    successTarget.classList.remove("d-none");
}
function showControllerError(message) {
    setAlert(controllerErrorBox, controllerSuccessBox, "error", message);
}
function showControllerSuccess(message) {
    setAlert(controllerErrorBox, controllerSuccessBox, "success", message);
}
function showRfidError(message) {
    setAlert(rfidErrorBox, rfidSuccessBox, "error", message);
}
function showRfidSuccess(message) {
    setAlert(rfidErrorBox, rfidSuccessBox, "success", message);
}
function updateContinueState() {
    if (!continueToLobbyButton) {
        return;
    }
    continueToLobbyButton.disabled = !bindingCompleted;
}
function updateBindButtonUi() {
    if (!bindControllerButton) {
        return;
    }
    if (bindingCompleted) {
        bindControllerButton.innerHTML = '<i class="fa-solid fa-check me-2"></i>Bereits gebunden';
        bindControllerButton.classList.remove("btn-primary");
        bindControllerButton.classList.add("btn-outline-secondary");
        return;
    }
    bindControllerButton.innerHTML = defaultBindButtonHtml;
    bindControllerButton.classList.remove("btn-outline-secondary");
    bindControllerButton.classList.add("btn-primary");
}
function updateReleaseButtonUi() {
    if (!releaseControllerButton) {
        return;
    }
    releaseControllerButton.innerHTML = defaultReleaseButtonHtml;
    if (bindingCompleted) {
        releaseControllerButton.classList.remove("btn-outline-secondary");
        releaseControllerButton.classList.add("btn-outline-danger");
        return;
    }
    releaseControllerButton.classList.remove("btn-outline-danger");
    releaseControllerButton.classList.add("btn-outline-secondary");
}
function setControllerBusy(isBusy) {
    updateBindButtonUi();
    updateReleaseButtonUi();
    if (bindControllerButton) {
        bindControllerButton.disabled = isBusy || !selectedController || bindingCompleted;
    }
    if (releaseControllerButton) {
        releaseControllerButton.disabled = isBusy || !bindingCompleted;
    }
    if (refreshControllersButton) {
        refreshControllersButton.disabled = isBusy || bindingCompleted;
    }
}
function setRfidBusy(isBusy) {
    if (saveRfidButton) {
        saveRfidButton.disabled = isBusy;
    }
    if (clearRfidButton) {
        clearRfidButton.disabled = isBusy;
    }
    if (rfidInput) {
        rfidInput.disabled = isBusy;
    }
}
function updateSelectedControllerText() {
    if (!selectedControllerText || !joinStatusText) {
        return;
    }
    if (!selectedController) {
        selectedControllerText.textContent = "Noch keiner ausgewählt";
        joinStatusText.textContent = bindingCompleted
            ? "Dein Account ist bereits gebunden. Du kannst direkt zur Lobby weitergehen."
            : "Du bist noch nicht an einen Controller gebunden.";
        return;
    }
    selectedControllerText.textContent = `${selectedController.controllerId} (${selectedController.controllerType})`;
    joinStatusText.textContent = bindingCompleted
        ? "Dein Account ist bereits an diesen Controller gebunden. Du kannst direkt zur Lobby weitergehen."
        : "Controller ausgewählt, aber noch nicht gebunden.";
}
function renderControllers(controllers) {
    if (!controllersList || !emptyState) {
        return;
    }
    controllersList.innerHTML = "";
    if (controllers.length === 0) {
        emptyState.classList.remove("d-none");
        if (!bindingCompleted) {
            selectedController = null;
        }
        updateSelectedControllerText();
        setControllerBusy(false);
        return;
    }
    emptyState.classList.add("d-none");
    const byId = new Map(controllers.map((controller) => [controller.controllerId, controller]));
    if (selectedController && !byId.has(selectedController.controllerId) && !bindingCompleted) {
        selectedController = null;
    }
    if (!selectedController && !bindingCompleted) {
        const localController = byId.get(localWebControllerId);
        selectedController = localController ?? controllers[0];
    }
    for (const controller of controllers) {
        const item = document.createElement("button");
        item.type = "button";
        item.className = "list-group-item list-group-item-action controller-item d-flex justify-content-between align-items-start gap-3";
        if (selectedController?.controllerId === controller.controllerId) {
            item.classList.add("active");
        }
        const left = document.createElement("div");
        left.className = "text-start";
        const title = document.createElement("div");
        title.className = "fw-semibold";
        title.textContent = controller.controllerType === "WEB" ? "Web-Controller" : "Hardware-Controller";
        const idLine = document.createElement("div");
        idLine.className = "small text-muted controller-value";
        idLine.textContent = controller.controllerId;
        left.appendChild(title);
        left.appendChild(idLine);
        const right = document.createElement("div");
        right.className = "d-flex flex-column align-items-end gap-1";
        const availabilityBadge = document.createElement("span");
        availabilityBadge.className = "badge rounded-pill text-bg-primary";
        availabilityBadge.textContent = "Verfügbar";
        right.appendChild(availabilityBadge);
        if (selectedController?.controllerId === controller.controllerId) {
            const selectedBadge = document.createElement("span");
            selectedBadge.className = bindingCompleted
                ? "badge rounded-pill text-bg-secondary"
                : "badge rounded-pill text-bg-primary";
            selectedBadge.textContent = bindingCompleted ? "Gebunden" : "Ausgewählt";
            right.appendChild(selectedBadge);
        }
        item.appendChild(left);
        item.appendChild(right);
        item.addEventListener("click", () => {
            if (bindingCompleted) {
                return;
            }
            selectedController = controller;
            updateSelectedControllerText();
            renderControllers(controllers);
            setControllerBusy(false);
        });
        controllersList.appendChild(item);
    }
    updateSelectedControllerText();
    setControllerBusy(false);
}
function applyExistingBinding(binding) {
    selectedController = {
        controllerId: binding.controllerId,
        controllerType: binding.controllerType,
        status: binding.connected ? "CONNECTED" : "DISCONNECTED",
        boundUserId: binding.userId,
    };
    bindingCompleted = true;
    sessionStorage.setItem(SESSION_BOUND_CONTROLLER_ID_KEY, binding.controllerId);
    sessionStorage.setItem(SESSION_BOUND_CONTROLLER_TYPE_KEY, binding.controllerType);
    localStorage.setItem(SESSION_BOUND_CONTROLLER_ID_KEY, binding.controllerId);
    localStorage.setItem(SESSION_BOUND_CONTROLLER_TYPE_KEY, binding.controllerType);
    updateSelectedControllerText();
    updateContinueState();
    updateBindButtonUi();
    updateReleaseButtonUi();
}
function getLocalWebControllerId() {
    const existing = sessionStorage.getItem(SESSION_WEB_CONTROLLER_ID_KEY);
    if (existing && existing.trim().length > 0) {
        return existing;
    }
    const generated = `web-${Math.random().toString(36).slice(2, 10)}`;
    sessionStorage.setItem(SESSION_WEB_CONTROLLER_ID_KEY, generated);
    return generated;
}
async function extractMessage(response) {
    const body = (await response.clone().text()).trim();
    if (!body) {
        return "";
    }
    const contentType = response.headers.get("Content-Type") ?? "";
    if (contentType.includes("application/json")) {
        try {
            const json = JSON.parse(body);
            const message = json.message ?? json.error ?? json.detail;
            if (typeof message === "string" && message.trim().length > 0) {
                return message.trim();
            }
        }
        catch {
            // keep fallback message
        }
    }
    return body;
}
async function isHtml404(response) {
    if (response.status !== 404) {
        return false;
    }
    const contentType = (response.headers.get("Content-Type") ?? "").toLowerCase();
    if (contentType.includes("text/html")) {
        return true;
    }
    const body = (await response.clone().text()).trim().toLowerCase();
    return body.startsWith("<!doctype html") || body.startsWith("<html");
}
async function requestGameApi(path, init) {
    try {
        return await fetch(`${gameApiBase}${path}`, init);
    }
    catch {
        throw new Error("Controller-Dienst ist nicht erreichbar.");
    }
}
async function toGameApiMessage(response, operation) {
    const rawMessage = await extractMessage(response);
    const message = rawMessage.toLowerCase().startsWith("<!doctype html") ? "" : rawMessage;
    const isTechnicalMessage = /^\d{3}\b/.test(message.trim());
    if (response.status >= 500) {
        return "Controller-Dienst ist aktuell nicht erreichbar.";
    }
    if (response.status === 401) {
        return "Sitzung abgelaufen oder ungueltig. Bitte neu einloggen.";
    }
    if (response.status === 403) {
        return "Aktion ist nicht erlaubt.";
    }
    if (operation === "register" && response.status === 404) {
        return "Controller-API wurde nicht gefunden.";
    }
    if ((operation === "load" || operation === "lobby") && response.status === 404) {
        return "Controller-API wurde nicht gefunden.";
    }
    if (operation === "bind") {
        if (response.status === 400) {
            return message || "Bitte prüfe deine Bind-Daten.";
        }
        if (response.status === 404) {
            return "Ausgewählter Controller wurde nicht gefunden.";
        }
        if (response.status === 409) {
            const normalized = message.toLowerCase();
            if (normalized.includes("type")) {
                return "Controller-Typ passt nicht zur Auswahl.";
            }
            if (normalized.includes("disconnected")) {
                return "Controller ist nicht mehr verbunden.";
            }
            if (normalized.includes("user")) {
                return "Dieser Benutzer ist bereits an einen Controller gebunden.";
            }
            return "Controller ist bereits belegt.";
        }
        if (response.status === 429) {
            return "Maximale Anzahl aktiver Spieler erreicht (99).";
        }
    }
    if (operation === "release") {
        if (response.status === 400) {
            return message || "Ungültige Benutzer-ID für Freigabe.";
        }
        if (response.status === 404) {
            return "Freigabe-API wurde nicht gefunden.";
        }
    }
    if (message.length > 0 && !isTechnicalMessage) {
        return message;
    }
    if (operation === "register") {
        return "Controller konnte nicht registriert werden. Bitte Seite neu laden.";
    }
    if (operation === "load") {
        return "Controller konnten nicht geladen werden. Bitte erneut versuchen.";
    }
    if (operation === "lobby") {
        return "Lobby-Daten konnten nicht geladen werden. Bitte erneut versuchen.";
    }
    if (operation === "bind") {
        return "Controller konnte nicht gebunden werden. Bitte erneut versuchen.";
    }
    return "Controller konnte nicht freigegeben werden. Bitte erneut versuchen.";
}
async function registerLocalController() {
    const response = await requestGameApi("/controllers/register", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
            controllerId: localWebControllerId,
            controllerType: "WEB",
        }),
    });
    if (!response.ok) {
        throw new Error(await toGameApiMessage(response, "register"));
    }
}
async function loadAvailableControllers() {
    if (loadingState) {
        loadingState.classList.remove("d-none");
        loadingState.textContent = "Controller werden geladen...";
    }
    const response = await requestGameApi("/controllers/available");
    if (!response.ok) {
        throw new Error(await toGameApiMessage(response, "load"));
    }
    const controllers = (await response.json());
    availableControllers = controllers.map((controller) => ({
        ...controller,
        controllerType: String(controller.controllerType).toUpperCase(),
    }));
    renderControllers(availableControllers);
    if (loadingState) {
        loadingState.classList.add("d-none");
    }
}
async function loadExistingBinding() {
    if (!me) {
        return null;
    }
    const response = await requestGameApi("/lobby/status");
    if (!response.ok) {
        throw new Error(await toGameApiMessage(response, "lobby"));
    }
    const lobby = (await response.json());
    return lobby.players.find((player) => player.userId === me?.id) ?? null;
}
async function bindSelectedController() {
    if (!me || !selectedController || !token) {
        return;
    }
    const response = await requestGameApi("/players/bind", {
        method: "POST",
        headers: {
            "Content-Type": "application/json",
            Authorization: `Bearer ${token}`,
        },
        body: JSON.stringify({
            controllerId: selectedController.controllerId,
            controllerType: selectedController.controllerType,
        }),
    });
    if (response.ok) {
        const boundControllerId = selectedController.controllerId;
        const boundControllerType = selectedController.controllerType;
        bindingCompleted = true;
        sessionStorage.setItem(SESSION_BOUND_CONTROLLER_ID_KEY, boundControllerId);
        sessionStorage.setItem(SESSION_BOUND_CONTROLLER_TYPE_KEY, boundControllerType);
        localStorage.setItem(SESSION_BOUND_CONTROLLER_ID_KEY, boundControllerId);
        localStorage.setItem(SESSION_BOUND_CONTROLLER_TYPE_KEY, boundControllerType);
        updateSelectedControllerText();
        updateContinueState();
        setControllerBusy(false);
        showControllerSuccess("Controller erfolgreich gebunden. Du kannst jetzt zur Lobby weitergehen.");
        availableControllers = availableControllers.filter((controller) => controller.controllerId !== boundControllerId);
        renderControllers(availableControllers);
        return;
    }
    const rawMessage = await extractMessage(response);
    if (response.status === 409 && rawMessage.toLowerCase().includes("user is already bound")) {
        const existingBinding = await loadExistingBinding();
        if (existingBinding) {
            applyExistingBinding(existingBinding);
        }
        else {
            bindingCompleted = true;
            updateSelectedControllerText();
            updateContinueState();
            updateBindButtonUi();
            updateReleaseButtonUi();
        }
        showControllerSuccess("Dein Account ist bereits gebunden. Du kannst direkt zur Lobby weitergehen.");
        renderControllers(availableControllers);
        return;
    }
    throw new Error(await toGameApiMessage(response, "bind"));
}
async function releaseBoundController() {
    if (!me) {
        return;
    }
    const response = await requestGameApi("/players/bind/" + encodeURIComponent(me.id), {
        method: "DELETE",
        headers: {
            Authorization: `Bearer ${token}`,
        },
    });
    if (!response.ok) {
        throw new Error(await toGameApiMessage(response, "release"));
    }
    bindingCompleted = false;
    selectedController = null;
    sessionStorage.removeItem(SESSION_BOUND_CONTROLLER_ID_KEY);
    sessionStorage.removeItem(SESSION_BOUND_CONTROLLER_TYPE_KEY);
    localStorage.removeItem(SESSION_BOUND_CONTROLLER_ID_KEY);
    localStorage.removeItem(SESSION_BOUND_CONTROLLER_TYPE_KEY);
    updateSelectedControllerText();
    updateContinueState();
    updateBindButtonUi();
    updateReleaseButtonUi();
    await loadAvailableControllers();
    showControllerSuccess("Controller wurde freigegeben. Bitte wähle einen Controller aus.");
    if (loadingState) {
        loadingState.classList.add("d-none");
    }
}
async function loadProfileData() {
    if (!token || !profileUsername || !currentRfid) {
        return;
    }
    me = await fetchMe(token);
    profileUsername.textContent = me.username;
    currentRfid.textContent = me.rfidTag && me.rfidTag.trim().length > 0
        ? me.rfidTag
        : "Keine RFID hinterlegt";
}
async function initialize() {
    if (!token) {
        redirectToLogin();
        return;
    }
    localWebControllerId = getLocalWebControllerId();
    try {
        await loadProfileData();
        await registerLocalController();
        const existingBinding = await loadExistingBinding();
        if (existingBinding) {
            applyExistingBinding(existingBinding);
            showControllerSuccess("Dein Account ist bereits gebunden. Du kannst direkt zur Lobby weitergehen.");
        }
        await loadAvailableControllers();
        updateSelectedControllerText();
        updateContinueState();
        updateBindButtonUi();
        updateReleaseButtonUi();
    }
    catch (error) {
        const message = error instanceof Error ? error.message : "Seite konnte nicht geladen werden.";
        if (shouldRedirectToLogin(message)) {
            redirectToLogin();
            return;
        }
        showControllerError(message);
        if (loadingState) {
            loadingState.classList.add("d-none");
        }
    }
}
if (refreshControllersButton) {
    refreshControllersButton.addEventListener("click", async () => {
        try {
            setControllerBusy(true);
            await loadAvailableControllers();
        }
        catch (error) {
            const message = error instanceof Error ? error.message : "Controller konnten nicht geladen werden.";
            showControllerError(message);
            if (loadingState) {
                loadingState.classList.add("d-none");
            }
        }
        finally {
            setControllerBusy(false);
        }
    });
}
if (bindControllerButton) {
    bindControllerButton.addEventListener("click", async () => {
        try {
            setControllerBusy(true);
            await bindSelectedController();
        }
        catch (error) {
            const message = error instanceof Error ? error.message : "Controller konnte nicht gebunden werden.";
            showControllerError(message);
        }
        finally {
            setControllerBusy(false);
            updateContinueState();
            updateBindButtonUi();
        }
    });
}
if (releaseControllerButton) {
    releaseControllerButton.addEventListener("click", async () => {
        try {
            setControllerBusy(true);
            await releaseBoundController();
        }
        catch (error) {
            const message = error instanceof Error ? error.message : "Controller konnte nicht freigegeben werden.";
            showControllerError(message);
        }
        finally {
            setControllerBusy(false);
            updateContinueState();
            updateBindButtonUi();
            updateReleaseButtonUi();
        }
    });
}
if (continueToLobbyButton) {
    continueToLobbyButton.addEventListener("click", () => {
        if (bindingCompleted) {
            redirectToLobby();
        }
    });
}
if (rfidForm &&
    rfidInput &&
    currentRfid &&
    saveRfidButton &&
    clearRfidButton &&
    rfidErrorBox &&
    rfidSuccessBox) {
    rfidForm.addEventListener("submit", async (event) => {
        event.preventDefault();
        const normalizedRfid = normalizeRfidTag(rfidInput.value);
        rfidInput.value = normalizedRfid;
        rfidErrorBox.classList.add("d-none");
        rfidErrorBox.textContent = "";
        rfidSuccessBox.classList.add("d-none");
        rfidSuccessBox.textContent = "";
        if (!rfidForm.checkValidity()) {
            rfidForm.classList.add("was-validated");
            return;
        }
        if (!token) {
            redirectToLogin();
            return;
        }
        setRfidBusy(true);
        try {
            await setMyRfid(token, normalizedRfid);
            await loadProfileData();
            showRfidSuccess("RFID wurde erfolgreich gespeichert.");
        }
        catch (error) {
            const message = error instanceof Error ? error.message : "RFID konnte nicht gespeichert werden.";
            if (shouldRedirectToLogin(message)) {
                redirectToLogin();
                return;
            }
            showRfidError(message);
        }
        finally {
            setRfidBusy(false);
        }
    });
    clearRfidButton.addEventListener("click", async () => {
        const hadRfidBefore = currentRfid.textContent.trim() !== "Keine RFID hinterlegt";
        rfidErrorBox.classList.add("d-none");
        rfidErrorBox.textContent = "";
        rfidSuccessBox.classList.add("d-none");
        rfidSuccessBox.textContent = "";
        if (!token) {
            redirectToLogin();
            return;
        }
        setRfidBusy(true);
        try {
            await clearMyRfid(token);
            rfidInput.value = "";
            rfidForm.classList.remove("was-validated");
            await loadProfileData();
            showRfidSuccess(hadRfidBefore ? "RFID wurde entfernt." : "Es war keine RFID hinterlegt.");
        }
        catch (error) {
            const message = error instanceof Error ? error.message : "RFID konnte nicht entfernt werden.";
            if (shouldRedirectToLogin(message)) {
                redirectToLogin();
                return;
            }
            showRfidError(message);
        }
        finally {
            setRfidBusy(false);
        }
    });
}
void initialize();
//# sourceMappingURL=idp-controller-select.js.map
