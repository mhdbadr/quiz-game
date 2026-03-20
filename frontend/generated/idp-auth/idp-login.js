import { TOKEN_STORAGE_KEY } from "./idp-config.js";
import { loginUser } from "./idp-client.js";
const form = document.getElementById("loginForm");
const usernameInput = document.getElementById("username");
const passwordInput = document.getElementById("password");
const errorBox = document.getElementById("loginError");
function resolveControllerSelectUrl() {
    // IntelliJ built-in server (63342) does not proxy /api to java-backend.
    if (window.location.port === "63342") {
        return "http://localhost/pages/controller-select.html";
    }
    return "./controller-select.html";
}
if (form && usernameInput && passwordInput && errorBox) {
    form.addEventListener("submit", async (event) => {
        event.preventDefault();
        errorBox.classList.add("d-none");
        errorBox.textContent = "";
        if (!form.checkValidity()) {
            form.classList.add("was-validated");
            return;
        }
        try {
            const tokenResponse = await loginUser({
                username: usernameInput.value.trim(),
                password: passwordInput.value,
            });
            sessionStorage.setItem(TOKEN_STORAGE_KEY, tokenResponse.token);
            window.location.href = resolveControllerSelectUrl();
        }
        catch (error) {
            errorBox.textContent = error instanceof Error ? error.message : "Login fehlgeschlagen";
            errorBox.classList.remove("d-none");
        }
    });
}
//# sourceMappingURL=idp-login.js.map