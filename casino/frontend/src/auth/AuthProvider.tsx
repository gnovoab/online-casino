import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
  type ReactNode,
} from "react";
import { ApiError, isLoginQueuedBehindLogout, logoutPlayer, refreshSession } from "../api/client";
import { clearAllUnresolved } from "../features/wallet/unresolved";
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
  const [notice, setNotice] = useState<"signed-out-other-tab" | null>(null);
  const [logoutInProgress, setLogoutInProgress] = useState(false);
  const sessionEpochRef = useRef(0);

  const setSession = useCallback((next: Session) => {
    // A fresh login supersedes any pending explicit logout and must clear the
    // protected-route suppression immediately (board #96 review blocker).
    sessionEpochRef.current += 1;
    setLogoutInProgress(false);
    setNotice(null);
    replaceStoredSession(next);
  }, []);

  const clearNotice = useCallback(() => {
    setNotice(null);
  }, []);

  const clearSession = useCallback(() => {
    // Bump the generation without dropping an exclusion the server just reported.
    wipeSession(getExcluded());
  }, []);

  const logout = useCallback(async () => {
    // Protect the intentional logout navigation from the protected-route guard:
    // wiping the session makes the route unauthenticated before the logout POST
    // resolves. Shell clears this only after it has landed on `/`.
    setLogoutInProgress(true);
    setNotice(null);
    wipeSession(false);
    const epochAtStart = sessionEpochRef.current;
    broadcastAuthEvent("logged-out");
    try {
      await logoutPlayer();
    } catch {
      /* local in-memory session is already cleared */
    }
    // A newer login/session wins over the stale logout: do not navigate to `/`
    // with a signed-out banner and release guard suppression so the new session
    // works immediately (board #96 review blocker).
    if (sessionEpochRef.current !== epochAtStart || isLoginQueuedBehindLogout()) {
      setLogoutInProgress(false);
      return false;
    }
    return true;
  }, []);

  const finishLogout = useCallback(() => {
    setLogoutInProgress(false);
  }, []);

  // Sibling-tab lifecycle events (ADR-005): token-free signals only; the refresh
  // cookie is already gone server-side, so this tab just drops its in-memory token.
  useEffect(
    () =>
      subscribeAuthEvents((type) => {
        const hadSession = getStoredSession() !== null;
        wipeSession(type === "self-excluded");
        setNotice(hadSession && type !== "self-excluded" ? "signed-out-other-tab" : null);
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
      .catch((error: unknown) => {
        // A 401 with no session means it ended: discard its unresolved wallet requests.
        // A network failure proves nothing, and a login meanwhile bumps the generation.
        if (
          error instanceof ApiError &&
          error.status === 401 &&
          getAuthGeneration() === bootGeneration &&
          getStoredSession() === null
        )
          clearAllUnresolved();
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, []);

  const value = useMemo(
    () => ({
      session,
      excluded,
      notice,
      loading,
      logoutInProgress,
      setSession,
      clearSession,
      clearNotice,
      logout,
      finishLogout,
    }),
    [
      session,
      excluded,
      notice,
      loading,
      logoutInProgress,
      setSession,
      clearSession,
      clearNotice,
      logout,
      finishLogout,
    ],
  );
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}
