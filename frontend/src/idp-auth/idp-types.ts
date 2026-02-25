export interface RegisterRequest {
  username: string;
  password: string;
  rfidTag?: string | null;
}

export interface LoginRequest {
  username: string;
  password: string;
}

export interface TokenResponse {
  token: string;
  type: string; // "Bearer"
}

export interface MeResponse {
  id: string;
  username: string;
  rfidTag?: string | null;
}