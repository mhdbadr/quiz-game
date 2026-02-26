import { registerUser } from "./idp-client.js";

const form = document.getElementById("registerForm") as HTMLFormElement | null;
const usernameInput = document.getElementById("username") as HTMLInputElement | null;
const rfidInput = document.getElementById("rfidTag") as HTMLInputElement | null;
const passwordInput = document.getElementById("password") as HTMLInputElement | null;
const passwordRepeatInput = document.getElementById("passwordRepeat") as HTMLInputElement | null;
const togglePasswordButton = document.getElementById("togglePassword") as HTMLButtonElement | null;
const submitButton = document.getElementById("registerSubmitButton") as HTMLButtonElement | null;
const errorBox = document.getElementById("registerError") as HTMLDivElement | null;
const successBox = document.getElementById("registerSuccess") as HTMLDivElement | null;

let isSubmitting = false;
const defaultSubmitButtonHtml = submitButton?.innerHTML ?? "Registrieren";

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

function setSubmittingState(submitting: boolean): void {
  if (!submitButton) {
    return;
  }

  submitButton.disabled = submitting;
  submitButton.innerHTML = submitting
    ? '<span class="spinner-border spinner-border-sm me-2" aria-hidden="true"></span>Registrierung läuft...'
    : defaultSubmitButtonHtml;
}

if (togglePasswordButton && passwordInput) {
  togglePasswordButton.addEventListener("click", () => {
    const isPassword = passwordInput.type === "password";
    passwordInput.type = isPassword ? "text" : "password";
  });
}

if (
  form &&
  usernameInput &&
  rfidInput &&
  passwordInput &&
  passwordRepeatInput &&
  errorBox &&
  successBox &&
  submitButton
) {
  form.addEventListener("submit", async (event) => {
    event.preventDefault();

    if (isSubmitting) {
      return;
    }

    errorBox.classList.add("d-none");
    errorBox.textContent = "";
    successBox.classList.add("d-none");
    successBox.textContent = "";

    const passwordsMatch = passwordInput.value === passwordRepeatInput.value;
    passwordRepeatInput.setCustomValidity(passwordsMatch ? "" : "Passwörter stimmen nicht überein");

    if (!form.checkValidity()) {
      form.classList.add("was-validated");
      return;
    }

    isSubmitting = true;
    setSubmittingState(true);

    try {
      const normalizedRfid = normalizeRfidTag(rfidInput.value);

      await registerUser({
        username: usernameInput.value.trim(),
        password: passwordInput.value,
        rfidTag: normalizedRfid.length > 0 ? normalizedRfid : undefined,
      });

      form.classList.add("d-none");
      successBox.textContent = "Registrierung erfolgreich. Weiterleitung zum Login in 3 Sekunden...";
      successBox.classList.remove("d-none");

      setTimeout(() => {
        window.location.href = "./login.html";
      }, 3000);
    } catch (error) {
      errorBox.textContent = error instanceof Error ? error.message : "Registrierung fehlgeschlagen";
      errorBox.classList.remove("d-none");
      isSubmitting = false;
      setSubmittingState(false);
    }
  });
}
