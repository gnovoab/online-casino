import { useEffect, useRef, useState, type FormEvent } from "react";
import { ApiError, createIdempotencyKey } from "../../api/client";
import {
  getMyBet,
  listMatches,
  listMyBets,
  placeSingleBet,
  type BetPageResponse,
  type BetResponse,
  type MatchListResponse,
  type MatchView,
  type MarketView,
  type PlacementResult,
  type SelectionView,
} from "../../api/football";
import { Banner } from "../../components/Banner";
import { Button } from "../../components/Button";
import { Input } from "../../components/Input";
import { Skeleton } from "../../components/Skeleton";
import {
  BET_STATUS_META,
  availabilityLabel,
  describePlacementError,
  formatInstant,
  formatPlay,
  isPendingBetStatus,
  selectionLabel,
  statusSummary,
  validateStake,
  type PlacementProblem,
} from "./footballState";
import "./football.css";

interface Draft {
  match: MatchView;
  market: MarketView;
  selection: SelectionView;
}

const draftKey = (draft: Draft) =>
  `${draft.match.seriesId}:${draft.market.marketId}:${draft.selection.selectionCode}`;

function notifyBalanceChanged() {
  window.dispatchEvent(new Event("casino:balance-changed"));
}

const BALANCE_CHANGED_STATUSES = new Set([
  "OPEN",
  "REJECTED_REFUNDED",
  "SETTLED_WON",
  "SETTLED_VOID",
]);

function useFixtures() {
  const [nonce, setNonce] = useState(0);
  const [state, setState] = useState<{
    key: number;
    data: MatchListResponse | null;
    failed: boolean;
  }>({
    key: -1,
    data: null,
    failed: false,
  });
  useEffect(() => {
    let cancelled = false;
    listMatches()
      .then((res) => {
        if (cancelled) return;
        if (!Array.isArray(res?.items)) throw new Error("Malformed matches response");
        setState({ key: nonce, data: res, failed: false });
      })
      .catch(() => {
        if (!cancelled) setState((prev) => ({ key: nonce, data: prev.data, failed: true }));
      });
    return () => {
      cancelled = true;
    };
  }, [nonce]);
  return {
    data: state.data,
    loading: state.key !== nonce,
    failed: state.failed,
    retry: () => setNonce((n) => n + 1),
  };
}

function useBets(page: number, refreshToken: number) {
  const [nonce, setNonce] = useState(0);
  const requestKey = `${page}:${refreshToken}:${nonce}`;
  const [state, setState] = useState<{
    key: string;
    data: BetPageResponse | null;
    failed: boolean;
  }>({ key: "", data: null, failed: false });
  useEffect(() => {
    let cancelled = false;
    listMyBets(page)
      .then((res) => {
        if (cancelled) return;
        if (!Array.isArray(res?.items)) throw new Error("Malformed bets response");
        setState({ key: requestKey, data: res, failed: false });
      })
      .catch(() => {
        if (!cancelled) setState((prev) => ({ key: requestKey, data: prev.data, failed: true }));
      });
    return () => {
      cancelled = true;
    };
  }, [page, refreshToken, nonce, requestKey]);
  return {
    data: state.data,
    loading: state.key !== requestKey,
    failed: state.failed,
    retry: () => setNonce((n) => n + 1),
  };
}

function Fixtures({
  matches,
  selectedKey,
  onSelect,
}: {
  matches: MatchView[];
  selectedKey: string | null;
  onSelect: (draft: Draft) => void;
}) {
  return (
    <ul className="stack football-list">
      {matches.map((match) => (
        <li key={match.seriesId}>
          <article
            className="card football-match"
            aria-labelledby={`match-${match.seriesId}-title`}
          >
            <p className="football-eyebrow">{match.competitionName}</p>
            <h3 id={`match-${match.seriesId}-title`}>
              {match.homeTeam} vs {match.awayTeam}
            </h3>
            <p className="hint">
              Kick-off <time dateTime={match.kickoffAt}>{formatInstant(match.kickoffAt)}</time>
            </p>
            {match.markets.length === 0 ? (
              <p className="hint">Markets are not available yet.</p>
            ) : (
              match.markets.map((market) => (
                <section
                  key={market.marketId}
                  className="football-market"
                  aria-labelledby={`market-${match.seriesId}-${market.marketId}-title`}
                >
                  <h4 id={`market-${match.seriesId}-${market.marketId}-title`}>
                    {market.name}{" "}
                    {market.status !== "OPEN" && (
                      <span className="badge badge-warning">
                        {availabilityLabel(market.status)}
                      </span>
                    )}
                  </h4>
                  <div className="football-selection-grid">
                    {market.selections.map((selection) => {
                      const key = `${match.seriesId}:${market.marketId}:${selection.selectionCode}`;
                      const open = market.status === "OPEN" && selection.status === "OPEN";
                      const status = market.status !== "OPEN" ? market.status : selection.status;
                      return (
                        <Button
                          key={selection.selectionCode}
                          type="button"
                          variant={selectedKey === key ? "primary" : "secondary"}
                          aria-pressed={selectedKey === key}
                          disabled={!open}
                          onClick={() => onSelect({ match, market, selection })}
                        >
                          <span>{selectionLabel(selection.selectionCode)}</span>
                          <span className="football-selection-odds">{selection.odds}</span>
                          {!open && (
                            <span className="football-selection-status">
                              {availabilityLabel(status)}
                            </span>
                          )}
                        </Button>
                      );
                    })}
                  </div>
                </section>
              ))
            )}
          </article>
        </li>
      ))}
    </ul>
  );
}

function Betslip({
  draft,
  onClear,
  onResult,
  onAttemptFinished,
}: {
  draft: Draft;
  onClear: () => void;
  onResult: (result: PlacementResult) => void;
  onAttemptFinished: () => void;
}) {
  const [stake, setStake] = useState("");
  const [stakeError, setStakeError] = useState<string | null>(null);
  const [problem, setProblem] = useState<PlacementProblem | null>(null);
  const [pending, setPending] = useState(false);
  const [cooldown, setCooldown] = useState(0);
  const keyRef = useRef<string | null>(null);
  const inFlightRef = useRef(false);
  const focusStakeRef = useRef(false);

  useEffect(() => {
    if (cooldown <= 0) return;
    const timer = setTimeout(() => setCooldown((seconds) => seconds - 1), 1000);
    return () => clearTimeout(timer);
  }, [cooldown]);

  useEffect(() => {
    if (!pending && focusStakeRef.current) {
      focusStakeRef.current = false;
      document.getElementById("football-stake")?.focus();
    }
  }, [pending, stakeError]);

  async function handleSubmit(event: FormEvent) {
    event.preventDefault();
    if (inFlightRef.current || pending || cooldown > 0) return;
    const parsed = validateStake(stake);
    if (parsed.error !== null || parsed.value === null) {
      setStakeError(parsed.error);
      setProblem(null);
      document.getElementById("football-stake")?.focus();
      return;
    }
    setStakeError(null);
    setProblem(null);
    inFlightRef.current = true;
    setPending(true);
    const idempotencyKey = keyRef.current ?? (keyRef.current = createIdempotencyKey());
    try {
      const result = await placeSingleBet(
        {
          seriesId: draft.match.seriesId,
          marketId: draft.market.marketId,
          selectionCode: draft.selection.selectionCode,
          stake: parsed.value,
          expectedOdds: draft.selection.odds,
          oddsVersion: draft.selection.oddsVersion,
        },
        idempotencyKey,
      );
      keyRef.current = null;
      onResult(result);
    } catch (error) {
      const apiError = error instanceof ApiError ? error : new ApiError(0, "NETWORK_ERROR");
      const nextProblem = describePlacementError(apiError);
      if (!nextProblem.keepIdempotencyKey) keyRef.current = null;
      setProblem(nextProblem);
      if (nextProblem.stakeError) {
        setStakeError(nextProblem.stakeError);
        focusStakeRef.current = true;
      }
      if (nextProblem.cooldownSeconds) setCooldown(nextProblem.cooldownSeconds);
    } finally {
      inFlightRef.current = false;
      setPending(false);
      onAttemptFinished();
    }
  }

  const problemText =
    problem?.cooldownSeconds !== undefined && cooldown > 0
      ? `Too many requests. Please wait ${cooldown} ${cooldown === 1 ? "second" : "seconds"} before trying again.`
      : problem?.message;

  return (
    <section className="card" aria-labelledby="football-betslip-title">
      <h2 id="football-betslip-title">Betslip — single bet</h2>
      <p className="hint">
        Play-money only: stakes are in PLAY credits, which have no cash value. Only single bets are
        supported in Slice 1 — no accumulators or real-money payments.
      </p>
      <p>
        <strong>
          {draft.match.homeTeam} vs {draft.match.awayTeam}
        </strong>
      </p>
      <dl className="profile-details">
        <dt>Market</dt>
        <dd>
          {draft.market.name} ({draft.market.marketId})
        </dd>
        <dt>Selection</dt>
        <dd>
          {selectionLabel(draft.selection.selectionCode)} ({draft.selection.selectionCode})
        </dd>
        <dt>Odds</dt>
        <dd>
          {draft.selection.odds} (version {draft.selection.oddsVersion})
        </dd>
      </dl>
      <form onSubmit={handleSubmit} noValidate aria-busy={pending || undefined}>
        <Input
          id="football-stake"
          label="Stake (PLAY credits)"
          inputMode="decimal"
          autoComplete="off"
          value={stake}
          disabled={pending}
          onChange={(event) => {
            setStake(event.target.value);
            setStakeError(null);
            setProblem(null);
            keyRef.current = null;
          }}
          hint="0.01 to 10,000.00 PLAY credits, up to 2 decimal places."
          error={stakeError ?? undefined}
        />
        {problem && (
          <Banner tone={problem.tone} politeness="assertive">
            {problemText}
          </Banner>
        )}
        <div className="modal-actions football-actions">
          <Button type="submit" loading={pending} disabled={cooldown > 0}>
            {pending ? "Placing bet..." : "Place bet"}
          </Button>
          <Button type="button" variant="secondary" disabled={pending} onClick={onClear}>
            Clear selection
          </Button>
        </div>
      </form>
    </section>
  );
}

function BetOutcome({
  bet,
  onRefresh,
  refreshing,
  error,
}: {
  bet: BetResponse;
  onRefresh: () => void;
  refreshing: boolean;
  error: string | null;
}) {
  const meta = BET_STATUS_META[bet.status];
  const assertive = meta.tone === "warning" || meta.tone === "danger";
  return (
    <section className="card" aria-labelledby="football-outcome-title">
      <h2 id="football-outcome-title">Latest bet result</h2>
      <Banner tone={meta.tone} politeness={assertive ? "assertive" : "polite"}>
        <strong>
          {bet.status === "OPEN" ? "Bet confirmed: Open" : `Bet status: ${meta.label}`}
        </strong>
        {" — "}
        {statusSummary(bet)}
      </Banner>
      <dl className="profile-details">
        <dt>Bet ID</dt>
        <dd>{bet.betId}</dd>
        <dt>Selection</dt>
        <dd>
          {bet.marketId} · {selectionLabel(bet.selectionCode)}
        </dd>
        <dt>Stake</dt>
        <dd className="football-amount">{formatPlay(bet.stake)}</dd>
        <dt>Accepted odds</dt>
        <dd>{bet.acceptedOdds}</dd>
        {bet.payoutAmount !== undefined && (
          <>
            <dt>Payout</dt>
            <dd className="football-amount">{formatPlay(bet.payoutAmount)}</dd>
          </>
        )}
      </dl>
      {isPendingBetStatus(bet.status) && (
        <Button type="button" variant="secondary" loading={refreshing} onClick={onRefresh}>
          Refresh status
        </Button>
      )}
      {error && (
        <Banner tone="warning" politeness="assertive">
          {error}
        </Banner>
      )}
    </section>
  );
}

function BetHistoryCard({ bet }: { bet: BetResponse }) {
  const meta = BET_STATUS_META[bet.status];
  return (
    <article className="card football-bet" aria-label={`Bet ${bet.betId}`}>
      <div className="football-bet-header">
        <h3>
          {bet.homeTeam} vs {bet.awayTeam}
        </h3>
        <span className={`badge badge-${meta.tone}`}>{meta.label}</span>
      </div>
      <p>{statusSummary(bet)}</p>
      <dl className="profile-details">
        <dt>Bet ID</dt>
        <dd>{bet.betId}</dd>
        <dt>Market</dt>
        <dd>
          {bet.marketId} · {selectionLabel(bet.selectionCode)}
        </dd>
        <dt>Stake</dt>
        <dd className="football-amount">{formatPlay(bet.stake)}</dd>
        <dt>Odds</dt>
        <dd>
          {bet.acceptedOdds} (v{bet.oddsVersion})
        </dd>
        {bet.payoutAmount !== undefined && (
          <>
            <dt>Payout</dt>
            <dd className="football-amount">{formatPlay(bet.payoutAmount)}</dd>
          </>
        )}
        <dt>Kick-off</dt>
        <dd>{formatInstant(bet.kickoffAt)}</dd>
        <dt>Placed</dt>
        <dd>{formatInstant(bet.createdAt)}</dd>
      </dl>
    </article>
  );
}

function BetHistory({
  page,
  onPage,
  refreshToken,
}: {
  page: number;
  onPage: (page: number) => void;
  refreshToken: number;
}) {
  const { data, loading, failed, retry } = useBets(page, refreshToken);
  const totalPages = data?.totalPages ?? 0;
  return (
    <section
      className="card"
      aria-labelledby="football-history-title"
      aria-busy={loading || undefined}
    >
      <div className="football-section-header">
        <h2 id="football-history-title">Bet History</h2>
        <Button type="button" variant="secondary" loading={loading} onClick={retry}>
          Refresh bets
        </Button>
      </div>
      <p className="hint">
        Settled outcomes reflect the play-money wallet ledger: WON is a payout, LOST has no wallet
        movement, and VOID or rejected wagers are refunds. Pending refunds and payouts are shown
        honestly and never count as settled.
      </p>
      {!data && loading && <Skeleton label="Loading bet history" variant="card" />}
      {!data && !loading && failed && (
        <Banner tone="warning" politeness="assertive">
          We couldn&apos;t load your bet history right now.{" "}
          <Button type="button" variant="secondary" loading={loading} onClick={retry}>
            Retry
          </Button>
        </Banner>
      )}
      {data && (
        <>
          {failed && (
            <Banner tone="warning" politeness="assertive">
              We couldn&apos;t refresh your bet history right now.{" "}
              <Button type="button" variant="secondary" loading={loading} onClick={retry}>
                Retry
              </Button>
            </Banner>
          )}
          {data.items.length === 0 ? (
            <p>
              No bets yet. Choose an open selection above to place your first single PLAY-credit
              bet.
            </p>
          ) : (
            <ul className="stack football-list">
              {data.items.map((bet) => (
                <li key={bet.betId}>
                  <BetHistoryCard bet={bet} />
                </li>
              ))}
            </ul>
          )}
          {totalPages > 1 && (
            <nav className="football-pagination" aria-label="Bet history pagination">
              <Button
                type="button"
                variant="secondary"
                disabled={page <= 0 || loading}
                onClick={() => onPage(page - 1)}
              >
                Previous
              </Button>
              <span aria-live="polite">
                Page {page + 1} of {totalPages} ({data.totalItems} bets)
              </span>
              <Button
                type="button"
                variant="secondary"
                disabled={page + 1 >= totalPages || loading}
                onClick={() => onPage(page + 1)}
              >
                Next
              </Button>
            </nav>
          )}
        </>
      )}
    </section>
  );
}

export function FootballPage() {
  const fixtures = useFixtures();
  const [draft, setDraft] = useState<Draft | null>(null);
  const [outcome, setOutcome] = useState<BetResponse | null>(null);
  const [outcomeError, setOutcomeError] = useState<string | null>(null);
  const [outcomeRefreshing, setOutcomeRefreshing] = useState(false);
  const [historyPage, setHistoryPage] = useState(0);
  const [historyRefresh, setHistoryRefresh] = useState(0);

  const selectedKey = draft ? draftKey(draft) : null;

  function handleResult(result: PlacementResult) {
    setOutcome(result.bet);
    setOutcomeError(null);
    setDraft(null);
    if (BALANCE_CHANGED_STATUSES.has(result.bet.status)) notifyBalanceChanged();
  }

  async function refreshOutcome() {
    if (!outcome || outcomeRefreshing) return;
    setOutcomeRefreshing(true);
    setOutcomeError(null);
    try {
      const latest = await getMyBet(outcome.betId);
      setOutcome(latest);
      if (BALANCE_CHANGED_STATUSES.has(latest.status)) notifyBalanceChanged();
      setHistoryRefresh((n) => n + 1);
    } catch {
      setOutcomeError("We couldn't refresh this bet status right now. Please try again.");
    } finally {
      setOutcomeRefreshing(false);
    }
  }

  return (
    <div className="stack">
      <div>
        <h1>Virtual Football</h1>
        <p role="note" className="hint">
          Play-money only — all stakes and returns use PLAY credits, which have no cash value.
          Pre-match single bets only; no real-money payments.
        </p>
      </div>
      <section className="card" aria-labelledby="football-fixtures-title">
        <div className="football-section-header">
          <h2 id="football-fixtures-title">Fixtures &amp; pre-match odds</h2>
          <Button
            type="button"
            variant="secondary"
            loading={fixtures.loading}
            onClick={fixtures.retry}
          >
            Refresh fixtures
          </Button>
        </div>
        <p className="hint">
          Only fresh, open markets can be selected. Expired, suspended, or closed markets are shown
          as unavailable.
        </p>
        {fixtures.failed && fixtures.data && (
          <Banner tone="warning" politeness="assertive">
            We couldn&apos;t refresh football fixtures right now.{" "}
            <Button
              type="button"
              variant="secondary"
              loading={fixtures.loading}
              onClick={fixtures.retry}
            >
              Retry
            </Button>
          </Banner>
        )}
        {fixtures.loading && !fixtures.data ? (
          <section aria-label="Loading fixtures" aria-busy="true">
            <span className="sr-only">Loading fixtures…</span>
            <div className="stack">
              <Skeleton decorative variant="card" />
              <Skeleton decorative variant="card" />
            </div>
          </section>
        ) : fixtures.failed && !fixtures.data ? (
          <Banner tone="warning" politeness="assertive">
            We couldn&apos;t load football fixtures right now.{" "}
            <Button
              type="button"
              variant="secondary"
              loading={fixtures.loading}
              onClick={fixtures.retry}
            >
              Retry
            </Button>
          </Banner>
        ) : fixtures.data && fixtures.data.items.length === 0 ? (
          <p>No fixtures are available right now.</p>
        ) : fixtures.data ? (
          <Fixtures
            matches={fixtures.data.items}
            selectedKey={selectedKey}
            onSelect={(next) => {
              setDraft(next);
              setOutcomeError(null);
            }}
          />
        ) : null}
      </section>
      {draft ? (
        <Betslip
          key={draftKey(draft)}
          draft={draft}
          onClear={() => setDraft(null)}
          onResult={handleResult}
          onAttemptFinished={() => setHistoryRefresh((n) => n + 1)}
        />
      ) : (
        <section className="card" aria-labelledby="football-betslip-title">
          <h2 id="football-betslip-title">Betslip — single bet</h2>
          <p className="hint">
            Select an open selection from a fixture above to place a single PLAY-credit bet.
          </p>
        </section>
      )}
      {outcome && (
        <BetOutcome
          bet={outcome}
          onRefresh={refreshOutcome}
          refreshing={outcomeRefreshing}
          error={outcomeError}
        />
      )}
      <BetHistory page={historyPage} onPage={setHistoryPage} refreshToken={historyRefresh} />
    </div>
  );
}
