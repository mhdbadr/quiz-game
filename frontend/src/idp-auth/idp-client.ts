import { IDP_BASE_URL } from "./idp-config.js";
import type { LoginRequest, MeResponse, RegisterRequest, TokenResponse } from "./idp-types.js";

const FALLBACK_IDP_BASE_URL = "http://localhost:8082/api/v1";

async function extractServerMessage(response: Response): Promise<string> {
  const body = (await response.text()).trim();
  if (!body) {
    return "";
  }

  const contentType = response.headers.get("Content-Type") ?? "";
  if (contentType.includes("application/json")) {
    try {
      const json = JSON.parse(body) as Record<string, unknown>;
      const message = json.message ?? json.error ?? json.detail;
      if (typeof message === "string" && message.trim().length > 0) {
        return message.trim();
      }
    } catch {
      // ignore JSON parse issues, fallback to plain text
    }
  }

  return body;
}

function buildDefaultMessage(response: Response): string {
  return `${response.status} ${response.statusText} (${response.url})`;
}

async function toUserMessage(response: Response, operation: "login" | "register" | "me"): Promise<string> {
  const serverMessage = await extractServerMessage(response);

  if (operation === "login" && response.status === 401) {
    return "Benutzername oder Passwort ist falsch.";
  }

  if (operation === "register") {
    if (response.status === 409) {
      return "Benutzername oder RFID ist bereits vergeben.";
    }
    if (response.status === 400) {
      return serverMessage || "Bitte prüfe deine Eingaben.";
    }
  }

  if (operation === "me" && response.status === 401) {
    return "Sitzung abgelaufen oder ungültig. Bitte neu einloggen.";
  }

  if (serverMessage.length > 0) {
    return serverMessage;
  }

  return buildDefaultMessage(response);
}

function resolveBaseUrls(): string[] {
  const baseUrls = [IDP_BASE_URL];
  if (IDP_BASE_URL !== FALLBACK_IDP_BASE_URL) {
    baseUrls.push(FALLBACK_IDP_BASE_URL);
  }
  return baseUrls;
}

async function requestWithFallback(path: string, init?: RequestInit): Promise<Response> {
  let lastError: Error | null = null;

  for (const baseUrl of resolveBaseUrls()) {
    try {
      const response = await fetch(`${baseUrl}${path}`, init);
      if (response.status !== 404) {
        return response;
      }
      lastError = new Error(buildDefaultMessage(response));
    } catch {
      lastError = new Error("Der Dienst ist aktuell nicht erreichbar. Bitte versuchen Sie es später erneut.");
    }
  }

  throw lastError ?? new Error("Request failed");
}

export async function registerUser(payload: RegisterRequest): Promise<void> {
  const response = await requestWithFallback("/users", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(payload),
  });

  if (!response.ok) {
    throw new Error(await toUserMessage(response, "register"));
  }
}

export async function loginUser(payload: LoginRequest): Promise<TokenResponse> {
  const response = await requestWithFallback("/auth/token", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(payload),
  });

  if (!response.ok) {
    throw new Error(await toUserMessage(response, "login"));
  }

  return (await response.json()) as TokenResponse;
}

export async function fetchMe(token: string): Promise<MeResponse> {
  const response = await requestWithFallback("/auth/me", {
    headers: { Authorization: `Bearer ${token}` },
  });

  if (!response.ok) {
    throw new Error(await toUserMessage(response, "me"));
  }

  return (await response.json()) as MeResponse;
}
