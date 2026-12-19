import { useEffect, useState } from "react";
import {
  ApiError,
  getMyWallet,
  type WalletResponse,
  type WalletTransactionResponse,
} from "../../api/client";
import { useAuth } from "../../auth/authContext";
import { Banner } from "../../components/Banner";
import { Button } from "../../components/Button";
import { Skeleton } from "../../components/Skeleton";
import { TransactionHistory } from "./TransactionHistory";
import { WalletMutationForm } from "./WalletMutationForm";
import { formatLocalTime, formatPlay, formatUtcTime, isWalletResponse } from "./wallet";
import "./wallet.css";

export function WalletPage() {
  const { session } = useAuth();
  const [wallet, setWallet] = useState<WalletResponse | null>(null);
  const [balanceError, setBalanceError] = useState(false);
  const [balanceLoading, setBalanceLoading] = useState(true);
  const [balanceAttempt, setBalanceAttempt] = useState(0);
  const [historyReload, setHistoryReload] = useState(0);

  useEffect(() => {
    let cancelled = false;
    getMyWallet()
      .then((res) => {
        if (cancelled) return;
        if (!isWalletResponse(res)) throw new Error("Malformed wallet response");
        setWallet(res);
        setBalanceError(false);
        setBalanceLoading(false);
      })
      .catch((error) => {
        if (cancelled) return;
        const apiError = error instanceof ApiError ? error : new ApiError(0, "NETWORK_ERROR");
        if (apiError.status === 403) return;
        setBalanceError(true);
        setBalanceLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [balanceAttempt]);

  // Session cleared by the api client (403 exclusion / terminal 401): the guard
  // redirects immediately; render nothing rather than flashing stale wallet data.
  if (!session) return null;

  function refreshBalance() {
    setBalanceLoading(true);
    setBalanceAttempt((n) => n + 1);
  }

  function handleApplied(result: WalletTransactionResponse) {
    setWallet((current) =>
      current ? { ...current, balance: result.balanceAfter, updatedAt: result.createdAt } : current,
    );
    setBalanceLoading(true);
    setBalanceAttempt((n) => n + 1);
    setHistoryReload((n) => n + 1);
    window.dispatchEvent(new Event("casino:balance-changed"));
  }

  return (
    <div className="stack">
      <div>
        <h1>Play-Money Wallet</h1>
        <p>PLAY credits are for fun only and have no cash value.</p>
      </div>
      <section className="card" aria-labelledby="wallet-balance-title">
        <h2 id="wallet-balance-title">Balance Summary</h2>
        {balanceError && (
          <Banner tone="warning" politeness="assertive">
            <span>We couldn’t load your balance right now. </span>
            <Button
              type="button"
              variant="secondary"
              loading={balanceLoading}
              onClick={refreshBalance}
            >
              Retry
            </Button>
          </Banner>
        )}
        {!balanceError && balanceLoading && !wallet ? (
          <section
            className="wallet-balance-loading"
            aria-label="Loading wallet balance"
            aria-busy="true"
          >
            <span className="sr-only">Loading wallet balance…</span>
            <Skeleton decorative variant="card" />
          </section>
        ) : wallet ? (
          <>
            <p className="wallet-balance" aria-live="polite">
              {formatPlay(wallet.balance)}
            </p>
            <p className="wallet-updated">
              Updated{" "}
              <time dateTime={wallet.updatedAt} title={formatUtcTime(wallet.updatedAt)}>
                {formatLocalTime(wallet.updatedAt)}
              </time>
            </p>
            <Button
              type="button"
              variant="secondary"
              loading={balanceLoading}
              onClick={refreshBalance}
            >
              Refresh Balance
            </Button>
          </>
        ) : null}
      </section>
      <div className="wallet-forms">
        <WalletMutationForm kind="deposit" onApplied={handleApplied} />
        <WalletMutationForm kind="withdraw" onApplied={handleApplied} />
      </div>
      <TransactionHistory reloadKey={historyReload} />
    </div>
  );
}
