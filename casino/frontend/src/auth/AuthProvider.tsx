import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { logoutPlayer, refreshSession } from "../api/client";
import { AuthContext, type Session } from "./authContext";

export function AuthProvider({ children }: { children: ReactNode }) {
  const [session, setSessionState] = useState<Session | null>(null);
  const [loading, setLoading] = useState(true);
  const manualMutationRef = useRef(false);

  const setSession = useCallback((next: Session) => {
    manualMutationRef.current = true;
    setSessionState(next);
  }, []);

  const clearSession = useCallback(() => {
    manualMutationRef.current = true;
    setSessionState(null);
  }, []);

  const logout = useCallback(async () => {
    manualMutationRef.current = true;
    try {
      await logoutPlayer();
    } catch {
      /* always clear local in-memory session even if network/server fails */
    } finally {
      setSessionState(null);
    }
  }, []);

  useEffect(() => {
    let active = true;
    refreshSession()
      .then((res) => {
        if (!active || manualMutationRef.current) return;
        setSessionState({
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
