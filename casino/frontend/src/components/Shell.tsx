import { useEffect, useRef, useState, useSyncExternalStore, type ReactNode } from "react";
import { Link, NavLink, useNavigate } from "react-router-dom";
import { useAuth } from "../auth/authContext";
import { getSessionUsername, subscribeSession } from "../auth/sessionStore";
import { Button } from "./Button";
import { Skeleton } from "./Skeleton";

export function Shell({ children }: { children: ReactNode }) {
  const { session, loading, logout } = useAuth();
  const username = useSyncExternalStore(subscribeSession, getSessionUsername);
  const navigate = useNavigate();
  const [loggingOut, setLoggingOut] = useState(false);
  const inFlightRef = useRef(false);
  const headerRef = useRef<HTMLElement>(null);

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
      await logout();
      navigate("/", { state: { signedOut: true } });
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
