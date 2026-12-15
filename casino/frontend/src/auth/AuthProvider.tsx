import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
  type ReactNode,
} from "react";
import { logoutPlayer, refreshSession } from "../api/client";
import { AuthContext, type Session } from "./authContext";
import { getStoredSession, setStoredSession, subscribeSession } from "./sessionStore";

export function AuthProvider({ children }: { children: ReactNode }) {
  const session = useSyncExternalStore(subscribeSession, getStoredSession);
  const [loading, setLoading] = useState(true);
  const mutationEpochRef = useRef(0);

  const setSession = useCallback((next: Session) => {
    mutationEpochRef.current += 1;
    setStoredSession(next);
  }, []);

  const clearSession = useCallback(() => {
    mutationEpochRef.current += 1;
    setStoredSession(null);
  }, []);

  const logout = useCallback(async () => {
    mutationEpochRef.current += 1;
    setStoredSession(null);
    try {
      await logoutPlayer();
    } catch {
      /* local in-memory session is already cleared */
    }
  }, []);

  useEffect(() => {
    let active = true;
    const bootEpoch = mutationEpochRef.current;
    refreshSession()
      .then((res) => {
        if (!active || mutationEpochRef.current !== bootEpoch) return;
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
    () => ({ session, loading, setSession, clearSession, logout }),
    [session, loading, setSession, clearSession, logout],
  );
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}
