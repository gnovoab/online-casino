import {
  useCallback,
  useEffect,
  useMemo,
  useState,
  useSyncExternalStore,
  type ReactNode,
} from "react";
import { logoutPlayer, refreshSession } from "../api/client";
import { broadcastAuthEvent, subscribeAuthEvents } from "./authSessionChannel";
import { AuthContext, type Session } from "./authContext";
import {
  getAuthGeneration,
  getExcluded,
  getStoredSession,
  replaceStoredSession,
  setStoredSession,
  subscribeSession,
  wipeSession,
} from "./sessionStore";

export function AuthProvider({ children }: { children: ReactNode }) {
  const session = useSyncExternalStore(subscribeSession, getStoredSession);
  const excluded = useSyncExternalStore(subscribeSession, getExcluded);
  const [loading, setLoading] = useState(true);

  const setSession = useCallback((next: Session) => {
    replaceStoredSession(next);
  }, []);

  const clearSession = useCallback(() => {
    // Bump the generation without dropping an exclusion the server just reported.
    wipeSession(getExcluded());
  }, []);

  const logout = useCallback(async () => {
    wipeSession(false);
    broadcastAuthEvent("logged-out");
    try {
      await logoutPlayer();
    } catch {
      /* local in-memory session is already cleared */
    }
  }, []);

  // Sibling-tab lifecycle events (ADR-005): token-free signals only; the refresh
  // cookie is already gone server-side, so this tab just drops its in-memory token.
  useEffect(
    () =>
      subscribeAuthEvents((type) => {
        wipeSession(type === "self-excluded");
      }),
    [],
  );

  useEffect(() => {
    let active = true;
    const bootGeneration = getAuthGeneration();
    refreshSession()
      .then((res) => {
        if (!active || getAuthGeneration() !== bootGeneration) return;
        setStoredSession({
          accessToken: res.accessToken,
          expiresAt: Date.now() + res.expiresInSeconds * 1000,
          lastLoginAt: res.lastLoginAt ?? null,
        });
      })
      .catch(() => {
        /* 401/network on boot simply means no active refresh cookie */
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, []);

  const value = useMemo(
    () => ({ session, excluded, loading, setSession, clearSession, logout }),
    [session, excluded, loading, setSession, clearSession, logout],
  );
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}
