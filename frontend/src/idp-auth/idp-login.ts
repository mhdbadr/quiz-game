import { TOKEN_STORAGE_KEY } from "./idp-config.js";
import { loginUser } from "./idp-client.js";

const form = document.getElementById("loginForm") as HTMLFormElement | null;
const usernameInput = document.getElementById("username") as HTMLInputElement | null;
const passwordInput = document.getElementById("password") as HTMLInputElement | null;
const errorBox = document.getElementById("loginError") as HTMLDivElement | null;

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
      window.location.href = "./controller-select.html";
    } catch (error) {
      errorBox.textContent = error instanceof Error ? error.message : "Login fehlgeschlagen";
      errorBox.classList.remove("d-none");
    }
  });
}
