import { registerUser } from "./idp-client.js";
const form = document.getElementById("registerForm");
const usernameInput = document.getElementById("username");
const rfidInput = document.getElementById("rfidTag");
const passwordInput = document.getElementById("password");
const passwordRepeatInput = document.getElementById("passwordRepeat");
const togglePasswordButton = document.getElementById("togglePassword");
const errorBox = document.getElementById("registerError");
const successBox = document.getElementById("registerSuccess");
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
if (togglePasswordButton && passwordInput) {
    togglePasswordButton.addEventListener("click", () => {
        const isPassword = passwordInput.type === "password";
        passwordInput.type = isPassword ? "text" : "password";
    });
}
if (form &&
    usernameInput &&
    rfidInput &&
    passwordInput &&
    passwordRepeatInput &&
    errorBox &&
    successBox) {
    form.addEventListener("submit", async (event) => {
        event.preventDefault();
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
        }
        catch (error) {
            errorBox.textContent = error instanceof Error ? error.message : "Registrierung fehlgeschlagen";
            errorBox.classList.remove("d-none");
        }
    });
}
//# sourceMappingURL=idp-register.js.map