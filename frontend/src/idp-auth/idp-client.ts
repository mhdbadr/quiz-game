import { DEFAULT_IDP_BASE_URL, IDP_BASE_URL } from "./idp-config.js";
import type { LoginRequest, MeResponse, RegisterRequest, TokenResponse } from "./idp-types.js";

const FALLBACK_IDP_BASE_URL = DEFAULT_IDP_BASE_URL.replace(/\/+$/, "");

type Operation = "login" | "register" | "me" | "rfid";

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

function isLikelyHtml(message: string): boolean {
  const normalized = message.trim().toLowerCase();
  return normalized.startsWith("<!doctype html") || normalized.startsWith("<html");
}

function isTechnicalStatusMessage(message: string): boolean {
  return /^\d{3}\b/.test(message.trim());
}

function buildDefaultMessage(operation: Operation): string {
  if (operation === "login") {
    return "Login konnte nicht abgeschlossen werden. Bitte erneut versuchen.";
  }
  if (operation === "register") {
    return "Registrierung konnte nicht abgeschlossen werden. Bitte erneut versuchen.";
  }
  if (operation === "me") {
    return "Profildaten konnten nicht geladen werden. Bitte erneut versuchen.";
  }
  return "RFID-Aktion konnte nicht abgeschlossen werden. Bitte erneut versuchen.";
}

async function toUserMessage(response: Response, operation: Operation): Promise<string> {
  const rawServerMessage = await extractServerMessage(response);
  const serverMessage = isLikelyHtml(rawServerMessage) ? "" : rawServerMessage;

  if (response.status >= 500) {
    return "Der Dienst ist aktuell nicht erreichbar. Bitte versuchen Sie es später erneut.";
  }

  if ((operation === "login" || operation === "register" || operation === "me") && response.status === 404) {
    return "Der Dienst ist aktuell nicht erreichbar. Bitte versuchen Sie es später erneut.";
  }

  if (operation === "login" && response.status === 401) {
    return "Benutzername oder Passwort ist falsch.";
  }
  if (operation === "login" && response.status === 403) {
    return "Anmeldung ist aktuell nicht erlaubt.";
  }

  if (operation === "register") {
    if (response.status === 409) {
      return "Benutzername oder RFID ist bereits vergeben.";
    }
    if (response.status === 400) {
      return serverMessage || "Bitte pruefe deine Eingaben.";
    }
  }

  if (operation === "me" && response.status === 401) {
    return "Sitzung abgelaufen oder ungueltig. Bitte neu einloggen.";
  }
  if (operation === "me" && response.status === 403) {
    return "Zugriff verweigert. Bitte neu einloggen.";
  }

  if (operation === "rfid") {
    if (response.status === 400) {
      return serverMessage || "RFID-Format ist ungueltig.";
    }
    if (response.status === 401) {
      return "Sitzung abgelaufen oder ungueltig. Bitte neu einloggen.";
    }
    if (response.status === 403) {
      return "RFID-Aktion ist fuer diesen Benutzer nicht erlaubt.";
    }
    if (response.status === 404) {
      if (serverMessage.toLowerCase().includes("user not found")) {
        return "Benutzer wurde nicht gefunden.";
      }
      return "RFID-Funktion im Backend nicht verfuegbar. Bitte Backend neu starten.";
    }
    if (response.status === 409) {
      return "Diese RFID ist bereits einem anderen Account zugeordnet.";
    }
  }

  if (serverMessage.length > 0 && !isTechnicalStatusMessage(serverMessage)) {
    return serverMessage;
  }

  return buildDefaultMessage(operation);
}

function resolveBaseUrls(): string[] {
  const baseUrls = [IDP_BASE_URL];
  if (IDP_BASE_URL !== FALLBACK_IDP_BASE_URL) {
    baseUrls.push(FALLBACK_IDP_BASE_URL);
  }
  return baseUrls;
}

async function isHtml404(response: Response): Promise<boolean> {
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

async function requestWithFallback(path: string, init?: RequestInit): Promise<Response> {
  let lastError: Error | null = null;
  const baseUrls = resolveBaseUrls();

  for (let i = 0; i < baseUrls.length; i++) {
    const baseUrl = baseUrls[i];
    const hasNextBase = i < baseUrls.length - 1;
    try {
      const response = await fetch(`${baseUrl}${path}`, init);
      if (hasNextBase && await isHtml404(response)) {
        continue;
      }
      return response;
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

export async function setMyRfid(token: string, rfidTag: string): Promise<void> {
  const response = await requestWithFallback("/auth/me/rfid", {
    method: "PUT",
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${token}`,
    },
    body: JSON.stringify({ rfidTag }),
  });

  if (!response.ok) {
    throw new Error(await toUserMessage(response, "rfid"));
  }
}

export async function clearMyRfid(token: string): Promise<void> {
  const response = await requestWithFallback("/auth/me/rfid", {
    method: "DELETE",
    headers: {
      Authorization: `Bearer ${token}`,
    },
  });

  if (!response.ok) {
    throw new Error(await toUserMessage(response, "rfid"));
  }
}
