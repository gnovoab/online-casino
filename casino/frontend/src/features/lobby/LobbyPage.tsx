import { useLocation } from "react-router-dom";
import { Banner } from "../../components/Banner";

export function LobbyPage() {
  const location = useLocation();
  const signedOut = (location.state as { signedOut?: boolean } | null)?.signedOut;
  return (
    <>
      <h1 className="display-heading">Casino Lobby</h1>
      {signedOut && <Banner tone="info">You have been signed out.</Banner>}
      <p role="note">For entertainment only — no real money.</p>
      <section aria-label="Lobby">
        <p>Games are coming soon.</p>
      </section>
    </>
  );
}
