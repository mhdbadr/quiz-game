import { TOKEN_STORAGE_KEY } from "./idp-config.js";
import { fetchMe } from "./idp-client.js";
const GAME_API_FALLBACK_BASE = "http://localhost:8080/api";
const localGameApiBase = `${window.location.origin}/api`.replace(/\/+$/, "");
const gameApiBases = localGameApiBase === GAME_API_FALLBACK_BASE
    ? [localGameApiBase]
    : [localGameApiBase, GAME_API_FALLBACK_BASE];
const SESSION_WEB_CONTROLLER_ID_KEY = "web_controller_id";
const profileUsername = document.getElementById("profileUsername");
const errorBox = document.getElementById("controllerError");
const successBox = document.getElementById("controllerSuccess");
const loadingState = document.getElementById("loadingState");
const emptyState = document.getElementById("emptyState");
const controllersList = document.getElementById("controllersList");
const selectedControllerText = document.getElementById("selectedControllerText");
const bindControllerButton = document.getElementById("bindControllerButton");
const refreshControllersButton = document.getElementById("refreshControllersButton");
const token = sessionStorage.getItem(TOKEN_STORAGE_KEY);
let me = null;
let selectedController = null;
let localWebControllerId = "";
function redirectToLogin() {
    window.location.href = "./login.html";
}
function redirectToLobby() {
    window.location.href = "../index.html";
}
function shouldRedirectToLogin(errorMessage) {
    const normalized = errorMessage.toLowerCase();
    return normalized.includes("sitzung abgelaufen") || normalized.includes("ungueltig");
}
function showError(message) {
    if (!errorBox || !successBox) {
        return;
    }
    successBox.classList.add("d-none");
    successBox.textContent = "";
    errorBox.textContent = message;
    errorBox.classList.remove("d-none");
}
function showSuccess(message) {
    if (!errorBox || !successBox) {
        return;
    }
    errorBox.classList.add("d-none");
    errorBox.textContent = "";
    successBox.textContent = message;
    successBox.classList.remove("d-none");
}
function setBusy(isBusy) {
    if (bindControllerButton) {
        bindControllerButton.disabled = isBusy || !selectedController;
    }
    if (refreshControllersButton) {
        refreshControllersButton.disabled = isBusy;
    }
}
function updateSelectedControllerText() {
    if (!selectedControllerText) {
        return;
    }
    if (!selectedController) {
        selectedControllerText.textContent = "Noch keiner ausgewählt";
        return;
    }
    selectedControllerText.textContent = `${selectedController.controllerId} (${selectedController.controllerType})`;
}
function renderControllers(controllers) {
    if (!controllersList || !emptyState) {
        return;
    }
    controllersList.innerHTML = "";
    if (controllers.length === 0) {
        emptyState.classList.remove("d-none");
        selectedController = null;
        updateSelectedControllerText();
        if (bindControllerButton) {
            bindControllerButton.disabled = true;
        }
        return;
    }
    emptyState.classList.add("d-none");
    const byId = new Map(controllers.map((controller) => [controller.controllerId, controller]));
    if (selectedController && !byId.has(selectedController.controllerId)) {
        selectedController = null;
    }
    if (!selectedController) {
        const localController = byId.get(localWebControllerId);
        selectedController = localController ?? controllers[0];
    }
    for (const controller of controllers) {
        const item = document.createElement("button");
        item.type = "button";
        item.className = "list-group-item list-group-item-action d-flex justify-content-between align-items-center controller-item";
        if (selectedController?.controllerId === controller.controllerId) {
            item.classList.add("active");
        }
        const left = document.createElement("div");
        left.className = "text-start";
        const title = document.createElement("div");
        title.className = "fw-semibold";
        title.textContent = controller.controllerId;
        const subtitle = document.createElement("div");
        subtitle.className = "small text-muted";
        subtitle.textContent = controller.controllerType === "WEB" ? "Web-Controller" : "Hardware-Controller";
        left.appendChild(title);
        left.appendChild(subtitle);
        const badge = document.createElement("span");
        badge.className = "badge rounded-pill text-bg-success";
        badge.textContent = controller.status;
        item.appendChild(left);
        item.appendChild(badge);
        item.addEventListener("click", () => {
            selectedController = controller;
            updateSelectedControllerText();
            renderControllers(controllers);
            if (bindControllerButton) {
                bindControllerButton.disabled = false;
            }
        });
        controllersList.appendChild(item);
    }
    updateSelectedControllerText();
    if (bindControllerButton) {
        bindControllerButton.disabled = false;
    }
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
    const body = (await response.text()).trim();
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
    let lastError = null;
    for (let i = 0; i < gameApiBases.length; i++) {
        const base = gameApiBases[i];
        const hasNext = i < gameApiBases.length - 1;
        try {
            const response = await fetch(`${base}${path}`, init);
            if (hasNext && await isHtml404(response)) {
                continue;
            }
            return response;
        }
        catch {
            lastError = new Error("Controller-Dienst ist nicht erreichbar.");
        }
    }
    throw lastError ?? new Error("Request failed");
}
async function toGameApiMessage(response, operation) {
    const rawMessage = await extractMessage(response);
    const message = rawMessage.toLowerCase().startsWith("<!doctype html") ? "" : rawMessage;
    if (response.status >= 500) {
        return "Controller-Dienst ist aktuell nicht erreichbar.";
    }
    if (operation === "load") {
        if (response.status === 404) {
            return "Controller-API wurde nicht gefunden.";
        }
    }
    if (operation === "bind") {
        if (response.status === 400) {
            return message || "Bitte pruefe deine Bind-Daten.";
        }
        if (response.status === 404) {
            return "Ausgewaehlter Controller wurde nicht gefunden.";
        }
        if (response.status === 409) {
            if (message.toLowerCase().includes("user")) {
                return "Dieser Benutzer ist bereits an einen Controller gebunden.";
            }
            if (message.toLowerCase().includes("type")) {
                return "Controller-Typ passt nicht zur Auswahl.";
            }
            if (message.toLowerCase().includes("disconnected")) {
                return "Controller ist nicht mehr verbunden.";
            }
            return "Controller ist bereits belegt.";
        }
        if (response.status === 429) {
            return "Maximale Anzahl aktiver Spieler erreicht (99).";
        }
    }
    return message || `${response.status} ${response.statusText}`;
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
    const normalizedControllers = controllers.map((controller) => ({
        ...controller,
        controllerType: String(controller.controllerType).toUpperCase(),
    }));
    renderControllers(normalizedControllers);
    if (loadingState) {
        loadingState.classList.add("d-none");
    }
}
async function bindSelectedController() {
    if (!me || !selectedController || !token) {
        return;
    }
    const response = await requestGameApi("/players/bind", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
            userId: me.id,
            username: me.username,
            controllerId: selectedController.controllerId,
            controllerType: selectedController.controllerType,
        }),
    });
    if (!response.ok) {
        throw new Error(await toGameApiMessage(response, "bind"));
    }
}
async function initialize() {
    if (!token) {
        redirectToLogin();
        return;
    }
    try {
        setBusy(true);
        me = await fetchMe(token);
        if (profileUsername) {
            profileUsername.textContent = me.username;
        }
        localWebControllerId = getLocalWebControllerId();
        await registerLocalController();
        await loadAvailableControllers();
    }
    catch (error) {
        const message = error instanceof Error ? error.message : "Initialisierung fehlgeschlagen.";
        if (shouldRedirectToLogin(message)) {
            redirectToLogin();
            return;
        }
        showError(message);
    }
    finally {
        setBusy(false);
    }
}
if (profileUsername &&
    errorBox &&
    successBox &&
    loadingState &&
    emptyState &&
    controllersList &&
    selectedControllerText &&
    bindControllerButton &&
    refreshControllersButton) {
    refreshControllersButton.addEventListener("click", async () => {
        try {
            setBusy(true);
            await loadAvailableControllers();
        }
        catch (error) {
            const message = error instanceof Error ? error.message : "Controller konnten nicht geladen werden.";
            showError(message);
        }
        finally {
            setBusy(false);
        }
    });
    bindControllerButton.addEventListener("click", async () => {
        try {
            setBusy(true);
            await bindSelectedController();
            showSuccess("Controller erfolgreich gebunden. Weiterleitung zur Lobby...");
            setTimeout(() => {
                redirectToLobby();
            }, 800);
        }
        catch (error) {
            const message = error instanceof Error ? error.message : "Controller konnte nicht gebunden werden.";
            showError(message);
        }
        finally {
            setBusy(false);
        }
    });
    initialize();
}
//# sourceMappingURL=idp-controller-select.js.map