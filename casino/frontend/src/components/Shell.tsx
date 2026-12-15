import { useRef, useState, type ReactNode } from "react";
import { Link, NavLink, useNavigate } from "react-router-dom";
import { useAuth } from "../auth/authContext";
import { Button } from "./Button";
import { Skeleton } from "./Skeleton";

export function Shell({ children }: { children: ReactNode }) {
  const { session, loading, logout } = useAuth();
  const navigate = useNavigate();
  const [loggingOut, setLoggingOut] = useState(false);
  const inFlightRef = useRef(false);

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
      <header className="site-header">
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
