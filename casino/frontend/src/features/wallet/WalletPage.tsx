import { useAuth } from "../../auth/authContext";
import { TransactionHistory } from "./TransactionHistory";

export function WalletPage() {
  const { session } = useAuth();

  // Session cleared by the api client (403 exclusion / terminal 401): the guard
  // redirects immediately; render nothing rather than flashing stale history.
  if (!session) return null;

  return (
    <div className="stack">
      <div>
        <h1>Play-Money Wallet</h1>
        <p>PLAY credits are for fun only and have no cash value.</p>
      </div>
      <TransactionHistory />
    </div>
  );
}
