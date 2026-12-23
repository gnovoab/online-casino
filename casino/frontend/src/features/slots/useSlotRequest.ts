import { useCallback, useEffect, useState } from "react";
import { ApiError } from "../../api/client";
import { getAuthGeneration, subscribeSession } from "../../auth/sessionStore";

type State<T> = { data: T | null; error: unknown; loading: boolean };

/**
 * One GET with manual retry. A failed attempt stays visible while its retry is
 * in flight; a `429` holds the retry until `Retry-After` has elapsed.
 * `load` must be referentially stable; its signal aborts on teardown or a session change.
 * `keepData` keeps the last good data when a later attempt fails.
 */
export function useSlotRequest<T>(load: (signal: AbortSignal) => Promise<T>, keepData = false) {
  const [state, setState] = useState<State<T>>({ data: null, error: null, loading: true });
  const [attempt, setAttempt] = useState(0);
  const [cooldown, setCooldown] = useState(0);

  useEffect(() => {
    let cancelled = false;
    const controller = new AbortController();
    const session = getAuthGeneration();
    const stop = () => {
      cancelled = true;
      controller.abort();
    };
    const unsubscribe = subscribeSession(() => {
      if (getAuthGeneration() !== session) stop();
    });
    load(controller.signal)
      .then((data) => {
        if (!cancelled) setState({ data, error: null, loading: false });
      })
      .catch((error: unknown) => {
        if (cancelled) return;
        setState((s) => ({ data: keepData ? s.data : null, error, loading: false }));
        setCooldown(
          error instanceof ApiError && error.status === 429 ? (error.retryAfterSeconds ?? 0) : 0,
        );
      });
    return () => {
      unsubscribe();
      stop();
    };
  }, [load, keepData, attempt]);

  useEffect(() => {
    if (cooldown <= 0) return;
    const timer = setTimeout(() => setCooldown((seconds) => seconds - 1), 1000);
    return () => clearTimeout(timer);
  }, [cooldown]);

  const retry = useCallback(() => {
    setState((current) => ({ ...current, loading: true }));
    setAttempt((n) => n + 1);
  }, []);

  return { ...state, cooldown, retry };
}
