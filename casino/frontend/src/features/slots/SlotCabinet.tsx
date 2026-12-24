import { useEffect, useRef, useState } from "react";
import { Link } from "react-router-dom";
import type { SlotGameConfig, SlotRound } from "../../api/slots";
import { Button } from "../../components/Button";
import { formatPlay } from "./formatPlay";
import { PaytableDialog } from "./PaytableDialog";
import { ReelResult } from "./ReelResult";
import { rateLimitText, useSpin } from "./useSpin";
import { winLines } from "./winLines";

type Props = {
  config: SlotGameConfig;
  /** The wallet balance, already formatted. */
  walletBalance: string | null;
  /** A wallet read is in flight, so `walletBalance` may be out of date. */
  walletLoading: boolean;
  /** Non-zero and new for each player retry of a failed wallet read, to announce its answer. */
  walletRetry: number;
  refetchBalance: () => void;
  refetchConfig: () => void;
  onNotFound: () => void;
};

export function SlotCabinet({
  config,
  walletBalance,
  walletLoading,
  walletRetry,
  refetchBalance,
  refetchConfig,
  onNotFound,
}: Props) {
  const game = useSpin(config, refetchBalance, refetchConfig);
  const { phase, round, notice, cooldown } = game;
  const tiers = config.coinValuesMinorUnits;
  const [chosen, setChosen] = useState(config.defaultCoinValueMinorUnits);
  const coin = tiers.includes(chosen) ? chosen : config.defaultCoinValueMinorUnits;
  const totalBet = formatPlay((coin * config.costInCredits) / 100);
  const loading = game.balance === null && walletLoading;
  let balance = loading ? null : walletBalance;
  if (game.balance !== null) balance = formatPlay(game.balance);
  const noticeRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (phase === "not-found") onNotFound();
  }, [phase, onNotFound]);

  useEffect(() => {
    if (notice?.tone === "danger") noticeRef.current?.focus();
  }, [notice]);

  const pending = phase === "unresolved";
  const settling = pending && round?.status === "PAYOUT_PENDING";
  const exhausted = pending && game.exhausted;
  const exhaustedText = settling
    ? "Settlement is taking longer than usual — your win is saved. Refresh status or check Wallet shortly."
    : "This spin is still confirming. Refresh status or check Wallet shortly.";
  // Each round is worded once, so a later balance change does not announce it again.
  const [spoken, setSpoken] = useState<{ round: SlotRound; text: string } | null>(null);
  if (round && !loading && (settling || phase === "ready") && spoken?.round !== round) {
    const total = `Total win ${formatPlay(round.totalWin ?? 0)}.`;
    const summary = round.totalWin
      ? `${winLines(config, round).join(". ")}. ${total}`
      : "No win this spin.";
    let text = round.totalWin ? `Win! ${summary}` : summary;
    if (game.source === "recovered") text = `Previous spin complete. ${summary}`;
    if (game.source === "payout" && round.status === "SETTLED") text = `Payout settled. ${total}`;
    if (settling) text = `${total} Payout settling.`;
    setSpoken({ round, text: balance === null ? text : `${text} Balance ${balance}.` });
  }
  const [betChanged, setBetChanged] = useState(false);
  // A retried balance is announced from its arrival until anything else happens.
  const now = [phase, round, notice, exhausted, game.refreshing];
  const [retry, setRetry] = useState({
    id: 0,
    waiting: false,
    heard: null as typeof now | null,
  });
  const updated = retry.heard?.every((value, i) => value === now[i]) ?? false;
  if (retry.id !== walletRetry) {
    setRetry({ id: walletRetry, waiting: walletRetry > 0, heard: null });
    if (walletRetry) setBetChanged(false);
  } else if (retry.waiting && game.balance === null && balance !== null) {
    setRetry({ ...retry, waiting: false, heard: now });
    setBetChanged(false);
  } else if (retry.heard && !updated) setRetry({ ...retry, heard: null });
  /** A later player action takes over from an announced retry. */
  const supersedeRetry = () => setRetry((current) => ({ ...current, heard: null }));
  let announcement = "";
  if (updated) announcement = `Balance updated. ${balance}.`;
  else if (betChanged) announcement = `Total bet ${totalBet}.`;
  else if (phase === "spinning") announcement = `Spin started. Total bet ${totalBet}.`;
  // Emptied while an unresolved round is re-read, so the same answer is announced again.
  else if (pending && game.refreshing) announcement = "";
  else if (notice?.tone === "info") announcement = notice.text;
  else if (exhausted) announcement = exhaustedText;
  else if (round) announcement = spoken?.round === round ? spoken.text : "";
  else if (pending) announcement = "Completing previous spin. Spin is disabled until it finishes.";
  else if (phase === "ready" && !notice) announcement = "Ready to spin.";

  const step = (delta: number) => {
    setChosen(tiers[tiers.indexOf(coin) + delta]!);
    setBetChanged(true);
    supersedeRetry();
    game.changeBet();
  };
  const betLocked = phase !== "ready";

  return (
    <>
      <p className="sr-only" aria-live="polite">
        {announcement}
      </p>
      <p className="sr-only" aria-live="assertive">
        {notice && notice.tone !== "info" ? (notice.spoken ?? notice.text) : ""}
      </p>
      <dl className="profile-details">
        <dt>Balance</dt>
        <dd aria-busy={loading}>{balance ?? "— PLAY"}</dd>
        <dt>Bet per spin</dt>
        <dd>{totalBet}</dd>
      </dl>
      <p>
        {formatPlay(coin / 100)} coin × {config.costInCredits} fixed lines
      </p>
      <PaytableDialog config={config} coin={coin} />
      <div className="slot-controls">
        <Button
          type="button"
          variant="secondary"
          disabled={betLocked || coin === tiers[0]}
          onClick={() => step(-1)}
        >
          Decrease bet
        </Button>
        <Button
          type="button"
          variant="secondary"
          disabled={betLocked || coin === tiers.at(-1)}
          onClick={() => step(1)}
        >
          Increase bet
        </Button>
        <Button
          type="button"
          loading={phase === "spinning"}
          disabled={phase !== "ready"}
          aria-label={phase === "spinning" ? undefined : `Spin, total bet ${totalBet}`}
          onClick={() => {
            setBetChanged(false);
            supersedeRetry();
            game.spin(coin);
          }}
        >
          {phase === "spinning" ? "Spinning…" : "Spin"}
        </Button>
      </div>
      {phase === "checking" && <p>Checking your previous spin…</p>}
      {pending && !exhausted && (
        <div className="banner banner-info">
          {settling
            ? "Payout settling… Your win is saved and will be added once settlement completes."
            : "Completing previous spin…"}
        </div>
      )}
      {notice && (!notice.wait || cooldown > 0) && (
        <div ref={noticeRef} tabIndex={-1} className={`banner banner-${notice.tone}`}>
          <p>
            {notice.wait
              ? rateLimitText(phase === "unknown" ? "spins" : "requests", cooldown)
              : notice.text}
          </p>
          {notice.walletLink && (
            <Link className="slot-link" to="/wallet">
              Go to Wallet
            </Link>
          )}
        </div>
      )}
      {phase === "unknown" && (
        <Button type="button" disabled={cooldown > 0} onClick={game.retrySpin}>
          Retry
        </Button>
      )}
      {exhausted && (
        <div className="banner banner-warning" role="group" aria-label="Spin status">
          <p>{exhaustedText}</p>
          <Button
            type="button"
            variant="secondary"
            loading={game.refreshing}
            disabled={cooldown > 0}
            onClick={game.refresh}
          >
            Refresh Status
          </Button>
        </div>
      )}
      {phase === "check-failed" && (
        <Button
          type="button"
          variant="secondary"
          loading={game.refreshing}
          disabled={cooldown > 0}
          onClick={game.refresh}
        >
          Retry
        </Button>
      )}
      <ReelResult config={config} round={round} ready={phase === "ready"} />
    </>
  );
}
