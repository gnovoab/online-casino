import { useCallback, useEffect, useRef, useState } from "react";
import { ApiError, createIdempotencyKey } from "../../api/client";
import {
  getLatestRound,
  getRound,
  postSpin,
  type SlotGameConfig,
  type SlotRound,
} from "../../api/slots";
import { getAuthGeneration, getStoredSession, subscribeSession } from "../../auth/sessionStore";
import { useRoundPolling } from "./useRoundPolling";

export type Phase =
  | "checking"
  | "check-failed"
  | "ready"
  | "spinning"
  | "unknown" // POST outcome not confirmed: only a same-key retry is allowed
  | "unresolved" // the server holds an active round
  | "blocked"
  | "not-found";

export type Notice = {
  tone: "info" | "warning" | "danger";
  text: string;
  /** Announced instead of `text` when the two differ. */
  spoken?: string;
  walletLink?: boolean;
  /** A `429` notice, shown only while the countdown runs. */
  wait?: boolean;
  /** A bet problem, cleared when the player changes the bet. */
  untilBetChange?: boolean;
};

type State = {
  phase: Phase;
  round: SlotRound | null;
  roundId: string | null;
  notice: Notice | null;
  /** Balance taken from the round response; `null` means read the wallet. */
  balance: number | null;
  refreshing: boolean;
  /** Automatic polling used its budget; only a manual read is left. */
  exhausted: boolean;
  /** How `round` arrived, which decides how it is announced. */
  source: "spin" | "recovered" | "payout";
};

const IDLE: State = {
  phase: "ready",
  round: null,
  roundId: null,
  notice: null,
  balance: null,
  refreshing: false,
  exhausted: false,
  source: "spin",
};

const COULD_NOT_CHECK = "We couldn’t check your previous spin. Retry status to continue.";
const UNCONFIRMED = "We couldn’t confirm that spin. Check the result before spinning again.";
const COULD_NOT_REFRESH = "We couldn’t refresh the status. Please try again.";
const ROUND_LOST = "We couldn’t find that spin. Refreshing the game may show your latest status.";
const BLOCKED = "You can’t play this game right now.";
const STILL_SETTLING = "Still settling. Your win is saved. You can refresh status again shortly.";
const isActive = (status: SlotRound["status"]) =>
  ["INITIATED", "WAGER_UNKNOWN", "PAYOUT_PENDING"].includes(status);
const info = (text: string): Notice => ({ tone: "info", text });
const warning = (text: string): Notice => ({ tone: "warning", text });
const danger = (text: string): Notice => ({ tone: "danger", text });

export const rateLimitText = (subject: "spins" | "requests", seconds: number) =>
  `Too many ${subject} right now. Please wait ${seconds} ${seconds === 1 ? "second" : "seconds"} before trying again.`;

/**
 * Spin controller (UI spec §4, §5): one in-memory idempotency key per intent, reused until a
 * terminal answer. Balances come only from the server; nothing here computes an outcome.
 */
export function useSpin(
  config: SlotGameConfig,
  refetchBalance: () => void,
  refetchConfig: () => void,
) {
  const { gameId } = config;
  const [state, setState] = useState<State>({ ...IDLE, phase: "checking" });
  const [cooldown, setCooldown] = useState(0);
  const latest = useRef({ config, refetchBalance, refetchConfig });
  // `session` is the auth generation: a key is never sent under another sign-in.
  const intent = useRef<{ key: string; coin: number; session: number; ambiguous?: boolean } | null>(
    null,
  );
  const busy = useRef(false);
  const mounted = useRef(true); // no request starts after unmount
  const generation = useRef(0); // a `recover()` reply from an older generation is dropped
  const reads = useRef(new AbortController()); // aborts the latest-round and manual reads
  const settlingRound = useRef(false); // the unresolved round held is `PAYOUT_PENDING`
  const retryAfter = useRef(0); // delays the first status read of a round

  useEffect(() => {
    latest.current = { config, refetchBalance, refetchConfig };
  });

  useEffect(() => {
    if (cooldown <= 0) return;
    const timer = setTimeout(() => setCooldown((seconds) => seconds - 1), 1000);
    return () => clearTimeout(timer);
  }, [cooldown]);

  /** Applies the `429` countdown; returns the notice to show for `error`. */
  const failure = useCallback(
    (error: unknown, subject: "spins" | "requests", text: string): Notice => {
      const seconds =
        error instanceof ApiError && error.status === 429 ? error.retryAfterSeconds : 0;
      if (!seconds) return warning(text);
      setCooldown(seconds);
      return { ...warning(rateLimitText(subject, seconds)), wait: true };
    },
    [],
  );

  const readWallet = useCallback((refetch = true) => {
    if (refetch) latest.current.refetchBalance();
    window.dispatchEvent(new Event("casino:balance-changed"));
  }, []);

  const stopReads = useCallback(() => {
    reads.current.abort();
    reads.current = new AbortController();
  }, []);

  const apply = useCallback(
    (round: SlotRound, recovered: boolean, notice: Notice | null = null, reconcile = false) => {
      const { status } = round;
      settlingRound.current = status === "PAYOUT_PENDING";
      retryAfter.current = round.retryAfterSeconds ?? 0;
      // A recovered settled round may be old, so the wallet is authoritative then.
      const balance =
        status === "SETTLED" && !recovered
          ? round.balanceAfterPayout
          : status === "PAYOUT_PENDING"
            ? round.balanceAfterWager
            : null;
      const active = isActive(status);
      setState((previous) => ({
        ...IDLE,
        source: recovered
          ? "recovered"
          : previous.phase !== "unresolved"
            ? "spin"
            : previous.round?.status === "PAYOUT_PENDING"
              ? "payout"
              : previous.source,
        phase: active ? "unresolved" : "ready",
        round: round.grid ? round : null,
        roundId: round.roundId,
        exhausted: active && previous.exhausted && previous.roundId === round.roundId,
        balance,
        notice:
          status === "RECONCILIATION_REQUIRED"
            ? info("Your previous spin needs a manual review. You can play a new spin.")
            : notice,
      }));
      readWallet(balance === null || reconcile);
    },
    [readWallet],
  );

  const recover = useCallback(
    async function check(notice: Notice | null = null) {
      const mine = ++generation.current;
      const session = getAuthGeneration();
      /** True for a superseded check; after a new sign-in, checks again as that player. */
      const discard = () => {
        if (mine !== generation.current) return true;
        if (getAuthGeneration() === session) return false;
        if (getStoredSession()) {
          intent.current = null;
          setState({ ...IDLE, phase: "checking" });
          void check();
        }
        return true;
      };
      try {
        const { signal } = reads.current;
        const round = await getLatestRound(gameId, latest.current.config, signal);
        if (discard()) return;
        if (round) return apply(round, true, notice);
        setState({ ...IDLE, notice });
      } catch (error) {
        if (discard()) return;
        const missing = error instanceof ApiError && error.errorCode === "GAME_NOT_FOUND";
        setState({
          ...IDLE,
          phase: missing ? "not-found" : "check-failed",
          notice: missing ? null : failure(error, "requests", COULD_NOT_CHECK),
        });
      }
      readWallet();
    },
    [gameId, apply, failure, readWallet],
  );

  useEffect(() => {
    const counter = generation;
    mounted.current = true;
    let session = getAuthGeneration();
    const unsubscribe = subscribeSession(() => {
      if (getAuthGeneration() === session) return;
      session = getAuthGeneration();
      stopReads();
    });
    void recover();
    return () => {
      unsubscribe();
      mounted.current = false;
      counter.current++;
      stopReads();
    };
  }, [recover, stopReads]);

  /** Ends the status reads on an answer that another read cannot change. */
  function endedBy(error: unknown) {
    if (!(error instanceof ApiError)) return false;
    if (error.errorCode === "ROUND_NOT_FOUND")
      setState({ ...IDLE, phase: "check-failed", notice: warning(ROUND_LOST) });
    else if (error.errorCode === "GAME_NOT_FOUND") setState({ ...IDLE, phase: "not-found" });
    else if (error.status === 403) setState({ ...IDLE, phase: "blocked", notice: danger(BLOCKED) });
    else return false;
    readWallet(); // the pre-wager balance must not come back
    return true;
  }

  /** One automatic status read; a failed one keeps the pending state. */
  async function poll(roundId: string, signal: AbortSignal) {
    try {
      const round = await getRound(gameId, roundId, latest.current.config, signal);
      if (signal.aborted) return null;
      // A read that changes nothing must not redraw, re-announce or re-read the wallet.
      const unchanged =
        isActive(round.status) && (round.status !== "PAYOUT_PENDING" || settlingRound.current);
      if (!unchanged) apply(round, false, null, round.status === "SETTLED");
      return isActive(round.status) ? { retryAfter: round.retryAfterSeconds ?? 0 } : null;
    } catch (error) {
      if (signal.aborted || endedBy(error)) return null;
      if (!(error instanceof ApiError)) return { retryAfter: 0 };
      // A `401` the client's token refresh did not clear: only the player can try again.
      if (error.status === 401) {
        exhaust();
        return null;
      }
      return { retryAfter: error.retryAfterSeconds ?? 0, limited: error.status === 429 };
    }
  }

  /** Ends automatic polling; a `429` wait still holds **Refresh Status**. */
  function exhaust(cooldownSeconds = 0) {
    if (cooldownSeconds) setCooldown(cooldownSeconds);
    const notice: Notice | null = cooldownSeconds
      ? { ...warning(rateLimitText("requests", cooldownSeconds)), wait: true }
      : null;
    setState((s) => ({ ...s, exhausted: true, notice: notice ?? s.notice }));
  }

  useRoundPolling(state.phase === "unresolved" ? state.roundId : null, retryAfter, poll, exhaust);

  async function onSpinError(error: unknown) {
    const code = error instanceof ApiError ? error.errorCode : "";
    const end = (phase: Phase, notice: Notice | null, roundId: string | null = null) => {
      if (phase !== "unknown") intent.current = null;
      setState({ ...IDLE, phase, notice, roundId });
      readWallet();
    };
    const recoverWith = (notice: Notice | null) => {
      intent.current = null;
      return recover(notice);
    };
    switch (code) {
      case "INSUFFICIENT_FUNDS":
        return end("ready", {
          untilBetChange: true,
          ...danger(
            "Not enough PLAY credits for this bet. Choose a lower bet or add play-money credits in your Wallet.",
          ),
          spoken:
            "Insufficient play-money credits. Choose a lower bet or visit your Wallet to add play-money credits.",
          walletLink: true,
        });
      case "VALIDATION_ERROR":
        latest.current.refetchConfig();
        // An earlier attempt may have been accepted: only the server's history can tell.
        if (intent.current?.ambiguous) return recoverWith(danger(UNCONFIRMED));
        return end("ready", {
          untilBetChange: true,
          ...danger("That bet isn’t available right now. Choose a bet and try again."),
        });
      case "IDEMPOTENCY_KEY_CONFLICT":
        return recoverWith(danger(UNCONFIRMED));
      case "ACTIVE_ROUND_IN_PROGRESS":
        return recoverWith(
          warning("An active spin is already in progress. Completing previous spin."),
        );
      case "ROUND_IN_PROGRESS": {
        const roundId = error instanceof ApiError ? error.roundId : undefined;
        if (!roundId) return recoverWith(null);
        settlingRound.current = false;
        retryAfter.current = (error as ApiError).retryAfterSeconds ?? 0;
        return end("unresolved", null, roundId);
      }
      case "WAGER_NOT_COMMITTED":
        return recoverWith(
          danger(
            "Your previous spin could not be placed. No PLAY credits were charged. You can start a new spin.",
          ),
        );
      case "GAME_NOT_FOUND":
        return end("not-found", null);
      case "GAME_ACCESS_DENIED":
      case "PLAYER_NOT_FOUND":
        return end("blocked", danger(BLOCKED));
      default:
        // Network, timeout, 5xx, 429 or an unreadable reply: the spin may exist.
        intent.current!.ambiguous = true;
        return end(
          "unknown",
          failure(
            error,
            "spins",
            "We couldn’t confirm your spin. Retry is safe and will not spin twice.",
          ),
        );
    }
  }

  /** Drops an intent from a superseded session, with everything shown for it. */
  function dropIfStale(current: { session: number }) {
    if (current.session === getAuthGeneration()) return false;
    intent.current = null;
    if (!getStoredSession()) return true; // signed out: the route is leaving
    setState({ ...IDLE, phase: "checking" });
    void recover();
    return true;
  }

  /** Sends, or resends, the current intent. The ref blocks a double submit. */
  async function send() {
    const current = intent.current;
    if (busy.current || !current || cooldown > 0 || dropIfStale(current)) return;
    busy.current = true;
    generation.current++;
    setState((s) => ({ ...s, phase: "spinning", notice: null }));
    try {
      const round = await postSpin(gameId, current.coin, current.key, latest.current.config);
      if (!mounted.current || dropIfStale(current)) return;
      intent.current = null;
      apply(round, false);
    } catch (error) {
      if (mounted.current && !dropIfStale(current)) await onSpinError(error);
    } finally {
      busy.current = false;
      // Left mid-spin: the wallet may have moved, and the header only re-reads on this event.
      if (!mounted.current) window.dispatchEvent(new Event("casino:balance-changed"));
    }
  }

  function spin(coin: number) {
    if (busy.current || intent.current || state.phase !== "ready" || cooldown > 0) return;
    intent.current = { key: createIdempotencyKey(), coin, session: getAuthGeneration() };
    void send();
  }

  /** One user-triggered status read; never a new POST, and no new automatic polling. */
  async function refresh() {
    const readable =
      state.phase === "check-failed" || (state.phase === "unresolved" && state.exhausted);
    if (busy.current || cooldown > 0 || !readable) return;
    busy.current = true;
    generation.current++;
    const session = getAuthGeneration();
    setState((s) => ({ ...s, refreshing: true, notice: null }));
    try {
      if (state.phase === "check-failed" || !state.roundId) return await recover();
      const { signal } = reads.current;
      const round = await getRound(gameId, state.roundId, latest.current.config, signal);
      if (!mounted.current || dropIfStale({ session })) return;
      apply(
        round,
        false,
        round.status === "PAYOUT_PENDING" ? info(STILL_SETTLING) : null,
        round.status === "SETTLED",
      );
    } catch (error) {
      if (!mounted.current || dropIfStale({ session })) return;
      if (endedBy(error)) return;
      const notice = failure(error, "requests", COULD_NOT_REFRESH);
      setState((s) => ({ ...s, refreshing: false, notice }));
    } finally {
      busy.current = false;
    }
  }

  const changeBet = useCallback(
    () => setState((s) => (s.notice?.untilBetChange ? { ...s, notice: null } : s)),
    [],
  );

  return {
    ...state,
    cooldown,
    changeBet,
    spin,
    retrySpin: () => void send(),
    refresh: () => void refresh(),
  };
}
