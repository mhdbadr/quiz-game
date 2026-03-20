// Utility functions for DOM manipulation and HTTP requests.

// Selects a single DOM element using a CSS selector.
export const qs = (selector) => document.querySelector(selector);

// Sends a GET request and parses the JSON response.
export async function fetchJson(url) {
    const response = await fetch(url, {
        headers: {
            Accept: "application/json",
        },
    });
    return parseJsonResponse(response);
}

// Sends a POST request with a JSON body and parses the JSON response.
export async function postJson(url, body) {
    const response = await fetch(url, {
        method: "POST",
        headers: {
            "Content-Type": "application/json",
            Accept: "application/json",
        },
        body: JSON.stringify(body),
    });
    return parseJsonResponse(response);
}

// Parses a JSON response and checks for HTTP errors.
export async function parseJsonResponse(response) {
    let data = {};

    try {
        data = await response.json();
    } catch (_error) {
        data = {};
    }

    if (!response.ok) {
        throw new Error(data.error || `Fehler: HTTP ${response.status}`);
    }

    return data;
}

// Escapes special characters in a string to prevent HTML injection.
export function escapeHtml(text) {
    return String(text)
        .replaceAll("&", "&amp;")
        .replaceAll("<", "&lt;")
        .replaceAll(">", "&gt;")
        .replaceAll('"', "&quot;")
        .replaceAll("'", "&#039;");
}
