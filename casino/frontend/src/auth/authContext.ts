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
  /** True after a terminal SELF_EXCLUDED/GAMSTOP_EXCLUDED wipe until next login. */
  excluded: boolean;
  /** User-visible session notice (ui-spec §3), e.g. signed out in a sibling tab. */
  notice: "signed-out-other-tab" | null;
  loading: boolean;
  /** True from an explicit logout until the Shell has landed on `/` (suppresses guard redirects). */
  logoutInProgress: boolean;
  setSession: (session: Session) => void;
  clearSession: () => void;
  clearNotice: () => void;
  /** Resolves true when this logout is still authoritative; false if a newer session superseded it. */
  logout: () => Promise<boolean>;
  finishLogout: () => void;
}

export const AuthContext = createContext<AuthState | null>(null);

export function useAuth(): AuthState {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error("useAuth must be used inside <AuthProvider>");
  return ctx;
}
