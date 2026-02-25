const meta = document.querySelector('meta[name="idp-base-url"]');
export const DEFAULT_IDP_BASE_URL = "http://localhost:8082/api/v1";
export const IDP_BASE_URL = (meta?.content?.trim() || DEFAULT_IDP_BASE_URL).replace(/\/+$/, "");
export const TOKEN_STORAGE_KEY = "idp_access_token";
//# sourceMappingURL=idp-config.js.map