// Lobby backend base URL.
export const LOBBY_API_BASE = "http://localhost/api/lobby";

// DOM query helpers.
export const qs = (s) => document.querySelector(s);
export const qsa = (s) => document.querySelectorAll(s);

// Local storage helpers.
export const readStorage = (key) => localStorage.getItem(key);
export const writeStorage = (key, value) => localStorage.setItem(key, value);
export const clearStorageKey = (key) => localStorage.removeItem(key);

// Return values of all checked checkboxes inside a container.
export function getCheckboxValues(container) {
    const inputs = container.querySelectorAll("input[type='checkbox']:checked");
    const values = [];
    inputs.forEach((input) => values.push(input.value));
    return values;
}

// GET JSON helper.
export async function fetchJson(url) {
    // fetch the URL with an Accept header to indicate we want JSON
    const response = await fetch(url, { headers: { Accept: "application/json" }, });
    // parse the JSON response
    return parseJsonResponse(response);
}

// POST JSON helper.
export async function postJson(url, body) {
    // fetch the URL with method POST
    const response = await fetch(url, {
        method: "POST",
        headers: {
        "Content-Type": "application/json",
        Accept: "application/json",
    },
    body: JSON.stringify(body),
   });
    // parse the JSON response
    return parseJsonResponse(response);
}

// Parse JSON response and handle errors.
export async function parseJsonResponse(response) {
    let data = {};
    // Parse JSON if possible, but don't fail if the body is empty or not valid JSON.
    try {
        data = await response.json();
    } catch (_error) {
        // Some endpoints might return empty bodies.
    }
    // If the response is not OK, throw an error with the message from the response or a generic one.
    if (!response.ok) { throw new Error(data.error || `Fehler: HTTP ${response.status}`); }
    return data;
}

// Escape HTML to avoid injecting unsafe strings into innerHTML.
export function escapeHtml(text) {
    return String(text)
        .replaceAll("&", "&amp;")
        .replaceAll("<", "&lt;")
        .replaceAll(">", "&gt;")
        .replaceAll('"', "&quot;")
        .replaceAll("'", "&#039;");
}