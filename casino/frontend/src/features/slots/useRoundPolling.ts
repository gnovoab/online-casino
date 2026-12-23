import { useEffect, useRef, type RefObject } from "react";
import { getAuthGeneration, subscribeSession } from "../../auth/sessionStore";

/** `game.timings` of the slot-engine `design/tokens.json`. */
const POLL_DELAYS_MS = [1000, 2000, 4000, 5000];
const POLL_BUDGET_MS = 60_000;

/**
 * One status read. Resolves to its `Retry-After` seconds (`0` if none) and whether it was a `429`,
 * or `null` to stop.
 */
type Poll = (
  roundId: string,
  signal: AbortSignal,
) => Promise<{ retryAfter: number; limited?: boolean } | null>;

/**
 * Bounded status polling (UI spec §4.4): one loop per round, one read at a time, no automatic
 * read past the budget. Unmount or a session change clears the timers and aborts the read.
 */
export function useRoundPolling(
  roundId: string | null,
  firstRetryAfter: RefObject<number>,
  poll: Poll,
  /** `cooldownSeconds` is the `Retry-After` of a `429` that spent the budget, else `0`. */
  onExhausted: (cooldownSeconds: number) => void,
) {
  const latest = useRef({ poll, onExhausted });
  useEffect(() => {
    latest.current = { poll, onExhausted };
  });

  useEffect(() => {
    if (!roundId) return;
    const controller = new AbortController();
    const session = getAuthGeneration();
    const startedAt = Date.now();
    let attempt = 0;
    let timer: ReturnType<typeof setTimeout> | undefined;
    // Also covers a read that never answers.
    const deadline = setTimeout(() => exhaust(), POLL_BUDGET_MS);

    function stop() {
      clearTimeout(timer);
      clearTimeout(deadline);
      controller.abort();
    }
    function exhaust(cooldownSeconds = 0) {
      stop();
      latest.current.onExhausted(cooldownSeconds);
    }
    function schedule(retryAfterSeconds: number, limited = false) {
      const backoff = POLL_DELAYS_MS[Math.min(attempt, POLL_DELAYS_MS.length - 1)]!;
      const delay = Math.max(backoff, retryAfterSeconds * 1000);
      if (Date.now() - startedAt + delay > POLL_BUDGET_MS) exhaust(limited ? retryAfterSeconds : 0);
      else timer = setTimeout(() => void run(), delay);
    }
    async function run() {
      // A throttled background tab can fire a timer long after it was due.
      if (Date.now() - startedAt > POLL_BUDGET_MS) return exhaust();
      attempt++;
      const next = await latest.current.poll(roundId!, controller.signal);
      if (controller.signal.aborted) return;
      if (next === null) stop();
      else schedule(next.retryAfter, next.limited);
    }

    const unsubscribe = subscribeSession(() => {
      if (getAuthGeneration() !== session) stop();
    });
    schedule(firstRetryAfter.current);
    return () => {
      unsubscribe();
      stop();
    };
  }, [roundId, firstRetryAfter]);
}
