import { useEffect, useRef, useState, useSyncExternalStore, type ReactNode } from "react";
import { Link, NavLink, useLocation, useMatch, useNavigate } from "react-router-dom";
import { apiRequest, type WalletResponse } from "../api/client";
import { useAuth } from "../auth/authContext";
import { getAuthGeneration, getSessionUsername, subscribeSession } from "../auth/sessionStore";
import { Button } from "./Button";
import { Skeleton } from "./Skeleton";

const BALANCE_FORMATTER = new Intl.NumberFormat("en-GB", {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
});

/** Phase 1 wallets settle only in PLAY credits; any other currency hides the badge. */
const WALLET_CURRENCIES = new Set(["PLAY"]);

/**
 * Header balance (AC-SITE-3): display-only. Fetches on session establish/change,
 * on entering /wallet or /profile, and on `casino:balance-changed` (dispatched
 * by wallet mutations, #31). No polling. Failures hide the badge silently;
 * 401 refresh / 403 wipe semantics stay in the api client. Rendered value is
 * keyed to the session access token (plus a generation guard on the response),
 * so logout/user-switch can never flash another player's balance.
 */
function useWalletBalance(): string | null {
  const { session } = useAuth();
  const { pathname } = useLocation();
  const [balance, setBalance] = useState<{ token: string; formatted: string } | null>(null);
  const [mutationTick, setMutationTick] = useState(0);

  useEffect(() => {
    const bump = () => setMutationTick((n) => n + 1);
    window.addEventListener("casino:balance-changed", bump);
    return () => window.removeEventListener("casino:balance-changed", bump);
  }, []);

  const token = session?.accessToken ?? null;
  const routeRefreshKey = pathname === "/wallet" || pathname === "/profile" ? pathname : null;

  useEffect(() => {
    if (!token) return;
    let cancelled = false;
    const generationAtFetch = getAuthGeneration();
    apiRequest<WalletResponse>("GET", "/v1/wallets/me")
      .then((res) => {
        if (cancelled || getAuthGeneration() !== generationAtFetch) return;
        if (
          typeof res.balance !== "number" ||
          !Number.isFinite(res.balance) ||
          typeof res.currency !== "string" ||
          !WALLET_CURRENCIES.has(res.currency)
        )
          throw new Error("Malformed wallet response");
        setBalance({
          token,
          formatted: `${BALANCE_FORMATTER.format(res.balance)} ${res.currency}`,
        });
      })
      .catch(() => {
        if (!cancelled) setBalance((current) => (current?.token === token ? null : current));
      });
    return () => {
      cancelled = true;
    };
  }, [token, routeRefreshKey, mutationTick]);

  return token && balance?.token === token ? balance.formatted : null;
}

export function Shell({ children }: { children: ReactNode }) {
  const { session, loading, logout, logoutInProgress, finishLogout } = useAuth();
  const username = useSyncExternalStore(subscribeSession, getSessionUsername);
  const balance = useWalletBalance();
  const navigate = useNavigate();
  const { pathname } = useLocation();
  // Compliance screens carry no game links (ui-spec 5.6 and 5.7).
  const onSelfExclusion = useMatch("/self-exclusion");
  const onResponsibleGambling = useMatch("/responsible-gambling");
  const [loggingOut, setLoggingOut] = useState(false);
  const inFlightRef = useRef(false);
  const headerRef = useRef<HTMLElement>(null);

  // Explicit logout suppresses the protected-route redirect until the Shell has
  // navigated to `/` and that location has committed; only then is the intent
  // cleared so later guest visits to protected routes redirect to /login again.
  useEffect(() => {
    if (logoutInProgress && !loggingOut && pathname === "/") finishLogout();
  }, [logoutInProgress, loggingOut, pathname, finishLogout]);

  // Keep --casino-header-height (scroll-padding/scroll-margin basis, WCAG 2.4.11)
  // in sync with the sticky header, which wraps taller on narrow viewports.
  useEffect(() => {
    const header = headerRef.current;
    if (!header) return;
    const root = document.documentElement;
    const update = () =>
      root.style.setProperty("--casino-header-height", `${header.offsetHeight}px`);
    update();
    const observer = typeof ResizeObserver === "undefined" ? null : new ResizeObserver(update);
    if (observer) observer.observe(header);
    else window.addEventListener("resize", update);
    return () => {
      observer?.disconnect();
      window.removeEventListener("resize", update);
      root.style.removeProperty("--casino-header-height");
    };
  }, []);

  async function handleLogout() {
    if (inFlightRef.current) return;
    inFlightRef.current = true;
    setLoggingOut(true);
    try {
      const completed = await logout();
      if (completed) navigate("/", { state: { signedOut: true } });
    } finally {
      inFlightRef.current = false;
      setLoggingOut(false);
    }
  }

  return (
    <>
      <a className="skip-link" href="#main-content">
        Skip to main content
      </a>
      <header ref={headerRef} className="site-header">
        <Link to="/">Online Casino</Link>
        <span className="badge">PLAY-MONEY ONLY · 18+</span>
        <nav aria-label="Primary">
          <NavLink to="/" end>
            Lobby
          </NavLink>
          <NavLink to="/responsible-gambling">Responsible Gambling</NavLink>
          {loading && <Skeleton label="Loading session" />}
          {!loading && !session && (
            <>
              <NavLink to="/login">Log In</NavLink>
              <NavLink to="/register">Register</NavLink>
            </>
          )}
          {!loading && session && (
            <>
              {username && <span className="header-username">{username}</span>}
              {balance && (
                <Link to="/wallet" className="badge balance-badge" aria-live="polite">
                  {balance}
                </Link>
              )}
              {!onSelfExclusion && !onResponsibleGambling && (
                <NavLink to="/football">Football</NavLink>
              )}
              <NavLink to="/wallet">Wallet</NavLink>
              <NavLink to="/profile">Profile</NavLink>
              <Button type="button" variant="secondary" loading={loggingOut} onClick={handleLogout}>
                Log Out
              </Button>
            </>
          )}
        </nav>
      </header>
      <main id="main-content" tabIndex={-1}>
        {children}
      </main>
      <footer className="site-footer">
        For-fun play-money platform (PLAY credits have no monetary value). Strictly 18+.{" "}
        <Link to="/responsible-gambling">Responsible gambling</Link>
      </footer>
    </>
  );
}
