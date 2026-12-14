import type { ReactNode } from "react";
import { Link } from "react-router-dom";
import { useAuth } from "../auth/authContext";

export function Shell({ children }: { children: ReactNode }) {
  const { session } = useAuth();
  return (
    <>
      <a className="skip-link" href="#main-content">
        Skip to main content
      </a>
      <header className="site-header">
        <Link to="/">Online Casino</Link>
        <span className="badge">PLAY-MONEY ONLY · 18+</span>
        <nav aria-label="Primary">
          <Link to="/">Lobby</Link>
          <Link to="/responsible-gambling">Responsible Gambling</Link>
          {!session && <Link to="/login">Log In</Link>}
          {!session && <Link to="/register">Register</Link>}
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
