const meta = document.querySelector('meta[name="idp-base-url"]');
export const IDP_BASE_URL = (meta?.content?.trim() || "http://localhost:8080/api/v1").replace(/\/+$/, "");
export const TOKEN_STORAGE_KEY = "idp_access_token";
//# sourceMappingURL=idp-config.js.map