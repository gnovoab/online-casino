import { useAuth } from "../../auth/authContext";
import { WalletMutationForm } from "./WalletMutationForm";
import "./wallet.css";

export function WalletPage() {
  const { session } = useAuth();

  // Session cleared by the api client (403 exclusion / terminal 401): the guard
  // redirects immediately; render nothing rather than flashing stale forms.
  if (!session) return null;

  function handleApplied() {
    window.dispatchEvent(new Event("casino:balance-changed"));
  }

  return (
    <div className="stack">
      <div>
        <h1>Play-Money Wallet</h1>
        <p>PLAY credits are for fun only and have no cash value.</p>
      </div>
      <div className="wallet-forms">
        <WalletMutationForm kind="deposit" onApplied={handleApplied} />
        <WalletMutationForm kind="withdraw" onApplied={handleApplied} />
      </div>
    </div>
  );
}
