// Utility functions for the web controller.

// Selects a single DOM element using a CSS selector.
export const qs = (selector) => document.querySelector(selector);

// Parses JSON from a payload-like value and falls back to an empty object on invalid input.
export function parseJsonPayload(payload) {
    if (!payload) return {};

    try {
        return JSON.parse(payload.toString());
    } catch (error) {
        console.error("Invalid JSON payload", error);
        return {};
    }
}

// Formats scores with two decimal places for a stable UI display.
export function formatScore(score) {
    return Number(score || 0).toFixed(2);
}

// Ensures that a topic prefix always ends with a trailing slash.
export function normalizeTopicPrefix(prefix) {
    if (!prefix) {
        return "group-20/";
    }

    return prefix.endsWith("/") ? prefix : `${prefix}/`;
}

// Builds a topic from a prefix and path segments.
export function buildTopic(prefix, ...segments) {
    return `${prefix}${segments.join("/")}`;
}
