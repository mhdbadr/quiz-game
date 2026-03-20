import { TOKEN_STORAGE_KEY } from "./idp-config.js";
import { clearMyRfid, fetchMe, setMyRfid } from "./idp-client.js";

const form = document.getElementById("rfidForm") as HTMLFormElement | null;
const rfidInput = document.getElementById("rfidTag") as HTMLInputElement | null;
const currentRfid = document.getElementById("currentRfid") as HTMLDivElement | null;
const profileUsername = document.getElementById("profileUsername") as HTMLSpanElement | null;
const clearRfidButton = document.getElementById("clearRfidButton") as HTMLButtonElement | null;
const saveRfidButton = document.getElementById("saveRfidButton") as HTMLButtonElement | null;
const errorBox = document.getElementById("rfidError") as HTMLDivElement | null;
const successBox = document.getElementById("rfidSuccess") as HTMLDivElement | null;

const token = sessionStorage.getItem(TOKEN_STORAGE_KEY);

function redirectToLogin(): void {
  window.location.href = "./login.html";
}

function showError(message: string): void {
  if (!errorBox || !successBox) {
    return;
  }

  successBox.classList.add("d-none");
  successBox.textContent = "";
  errorBox.textContent = message;
  errorBox.classList.remove("d-none");
}

function showSuccess(message: string): void {
  if (!errorBox || !successBox) {
    return;
  }

  errorBox.classList.add("d-none");
  errorBox.textContent = "";
  successBox.textContent = message;
  successBox.classList.remove("d-none");
}

function normalizeRfidTag(value: string): string {
  const compact = value
    .trim()
    .toUpperCase()
    .replace(/[\s:-]+/g, "");

  if (compact.length === 0) {
    return "";
  }

  return compact.match(/.{1,2}/g)?.join(" ") ?? compact;
}

function setBusy(isBusy: boolean): void {
  if (!saveRfidButton || !clearRfidButton || !rfidInput) {
    return;
  }

  saveRfidButton.disabled = isBusy;
  clearRfidButton.disabled = isBusy;
  rfidInput.disabled = isBusy;
}

function shouldRedirectToLogin(errorMessage: string): boolean {
  const normalized = errorMessage.toLowerCase();
  return normalized.includes("sitzung abgelaufen") || normalized.includes("ungueltig");
}

async function loadProfileData(): Promise<void> {
  if (!token || !profileUsername || !currentRfid) {
    return;
  }

  const me = await fetchMe(token);
  profileUsername.textContent = me.username;
  currentRfid.textContent = me.rfidTag && me.rfidTag.trim().length > 0
    ? me.rfidTag
    : "Keine RFID hinterlegt";
}

if (!token) {
  redirectToLogin();
} else if (
  form &&
  rfidInput &&
  currentRfid &&
  profileUsername &&
  clearRfidButton &&
  saveRfidButton &&
  errorBox &&
  successBox
) {
  loadProfileData().catch((error) => {
    const message = error instanceof Error ? error.message : "Profildaten konnten nicht geladen werden.";
    if (shouldRedirectToLogin(message)) {
      redirectToLogin();
      return;
    }
    showError(message);
  });

  form.addEventListener("submit", async (event) => {
    event.preventDefault();

    const normalizedRfid = normalizeRfidTag(rfidInput.value);
    rfidInput.value = normalizedRfid;

    errorBox.classList.add("d-none");
    errorBox.textContent = "";
    successBox.classList.add("d-none");
    successBox.textContent = "";

    if (!form.checkValidity()) {
      form.classList.add("was-validated");
      return;
    }

    setBusy(true);
    try {
      await setMyRfid(token, normalizedRfid);
      await loadProfileData();
      showSuccess("RFID wurde erfolgreich gespeichert.");
    } catch (error) {
      const message = error instanceof Error ? error.message : "RFID konnte nicht gespeichert werden.";
      if (shouldRedirectToLogin(message)) {
        redirectToLogin();
        return;
      }
      showError(message);
    } finally {
      setBusy(false);
    }
  });

  clearRfidButton.addEventListener("click", async () => {
    const hadRfidBefore = currentRfid.textContent.trim() !== "Keine RFID hinterlegt";

    errorBox.classList.add("d-none");
    errorBox.textContent = "";
    successBox.classList.add("d-none");
    successBox.textContent = "";

    setBusy(true);
    try {
      await clearMyRfid(token);
      rfidInput.value = "";
      form.classList.remove("was-validated");
      await loadProfileData();
      showSuccess(hadRfidBefore ? "RFID wurde entfernt." : "Es war keine RFID hinterlegt.");
    } catch (error) {
      const message = error instanceof Error ? error.message : "RFID konnte nicht entfernt werden.";
      if (shouldRedirectToLogin(message)) {
        redirectToLogin();
        return;
      }
      showError(message);
    } finally {
      setBusy(false);
    }
  });
}
