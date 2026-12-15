import { useLocation } from "react-router-dom";
import { Banner } from "../../components/Banner";

export function LobbyPage() {
  const location = useLocation();
  const signedOut = (location.state as { signedOut?: boolean } | null)?.signedOut;
  return (
    <>
      <h1>Online Casino (Play Money)</h1>
      {signedOut && <Banner tone="info">You have been signed out.</Banner>}
      <p role="note">For entertainment only — no real money.</p>
      <section aria-label="Lobby">
        <p>Walking skeleton ready for Phase 1 implementation.</p>
      </section>
    </>
  );
}
