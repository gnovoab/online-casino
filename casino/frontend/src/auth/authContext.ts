import { createContext, useContext } from "react";

/** Access-token session held in memory only (never Web Storage). */
export interface Session {
  accessToken: string;
  /** Absolute expiry, epoch milliseconds. */
  expiresAt: number;
  lastLoginAt: string | null;
}
export interface AuthState {
  session: Session | null;
  setSession: (session: Session) => void;
  clearSession: () => void;
}

export const AuthContext = createContext<AuthState | null>(null);

export function useAuth(): AuthState {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error("useAuth must be used inside <AuthProvider>");
  return ctx;
}
