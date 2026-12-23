import { act, renderHook, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { getExcluded, replaceStoredSession, wipeSession } from "../../auth/sessionStore";
import { exhaustPolling } from "../../test/exhaustPolling";
import { slotConfig } from "../../test/slotTestData";
import { useSpin } from "./useSpin";

const ROUNDS = "/v1/slots/classic-3reel/rounds";
const LATEST = `${ROUNDS}/latest`;
const BY_ID = `${ROUNDS}/r-1`;
const exhaust = () => exhaustPolling(BY_ID);

type Reply = { status: number; body?: unknown; headers?: Record<string, string> } | "offline";

const ok = (body: unknown, status = 200): Reply => ({ status, body });
const none: Reply = { status: 204 };
const problem = (status: number, errorCode: string, extra: object = {}): Reply => ({
  status,
  body: { errorCode, ...extra },
});

const steps = [
  { type: "SPIN_LAND", grid: Array(3).fill(["LEMON", "CHERRY", "LEMON"]) },
  { type: "ROUND_COMPLETE", totalWinMinorUnits: 500 },
];
const round = (status: string, extra: object = {}) => ({
  roundId: "r-1",
  status,
  totalWin: 5,
  balanceAfterWager: 99,
  balanceAfterPayout: status === "SETTLED" ? 104 : null,
  currency: "PLAY",
  steps,
  ...extra,
});
const settled = ok(round("SETTLED"));
const limited: Reply = {
  status: 429,
  body: { errorCode: "RATE_LIMIT_EXCEEDED" },
  headers: { "Retry-After": "1" },
};

/** Replies per `METHOD path`, in order; the last reply repeats. */
function serve(routes: Record<string, Reply[]>) {
  const replies: Record<string, Reply[]> = { [`GET ${LATEST}`]: [none], ...routes };
  const fn = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>((url, init) => {
    const queue = replies[`${init?.method} ${url}`] ?? [problem(404, "UNKNOWN")];
    const reply = queue.length > 1 ? queue.shift()! : queue[0]!;
    if (reply === "offline") return Promise.reject(new TypeError("offline"));
    return Promise.resolve(
      new Response(reply.status === 204 ? null : JSON.stringify(reply.body ?? {}), {
        status: reply.status,
        headers: reply.headers,
      }),
    );
  });
  vi.stubGlobal("fetch", fn);
  return fn;
}

const spins = (fn: ReturnType<typeof serve>) =>
  fn.mock.calls
    .filter(([url, init]) => url === ROUNDS && init?.method === "POST")
    .map(([, init]) => ({
      key: (init!.headers as Record<string, string>)["Idempotency-Key"],
      body: init!.body,
    }));

async function open(routes: Record<string, Reply[]> = {}) {
  const fetchFn = serve(routes);
  const refetchBalance = vi.fn();
  const refetchConfig = vi.fn();
  const { result } = renderHook(() => useSpin(slotConfig, refetchBalance, refetchConfig));
  await waitFor(() => expect(result.current.phase).not.toBe("checking"));
  return { fetchFn, result, refetchBalance, refetchConfig };
}

type Game = Awaited<ReturnType<typeof open>>["result"];
const spin = (game: Game) => act(async () => game.current.spin(20));

beforeEach(() => {
  vi.useFakeTimers({ shouldAdvanceTime: true });
  wipeSession(false);
});
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("useSpin", () => {
  it("sends the bet only and takes grid and balance from the server", async () => {
    const { fetchFn, result } = await open({ [`POST ${ROUNDS}`]: [settled] });
    await spin(result);

    expect(result.current).toMatchObject({ phase: "ready", balance: 104 });
    expect(result.current.round?.grid).toHaveLength(3);
    expect(spins(fetchFn)).toEqual([
      { key: expect.stringMatching(/^[\w-]{8,128}$/), body: '{"coinValueMinorUnits":20}' },
    ]);
  });

  it("sends one request for a double submit, and a new key for the next spin", async () => {
    const { fetchFn, result } = await open({ [`POST ${ROUNDS}`]: [settled] });
    await act(async () => {
      result.current.spin(20);
      result.current.spin(20);
    });
    expect(spins(fetchFn)).toHaveLength(1);

    await spin(result);
    expect(spins(fetchFn)).toHaveLength(2);
    expect(spins(fetchFn)[0]!.key).not.toBe(spins(fetchFn)[1]!.key);
  });

  it.each<[string, Reply]>([
    ["the network fails", "offline"],
    ["the service is unavailable", problem(503, "SERVICE_UNAVAILABLE")],
    ["the reply is unreadable", ok(round("SETTLED", { steps: null }))],
  ])("retries with the same key and body when %s", async (_name, failure) => {
    const { fetchFn, result } = await open({ [`POST ${ROUNDS}`]: [failure, settled] });
    await spin(result);
    expect(result.current.phase).toBe("unknown");
    expect(result.current.notice?.text).toMatch(/will not spin twice/);

    await spin(result); // a new spin is refused while the outcome is unknown
    expect(spins(fetchFn)).toHaveLength(1);
    await act(async () => result.current.retrySpin());
    expect(spins(fetchFn)[1]).toEqual(spins(fetchFn)[0]);
    expect(result.current.phase).toBe("ready");
  });

  it("counts down Retry-After on 429", async () => {
    const { result } = await open({ [`POST ${ROUNDS}`]: [limited] });
    await spin(result);
    expect(result.current).toMatchObject({ phase: "unknown", cooldown: 1 });
    expect(result.current.notice).toMatchObject({ wait: true });
    await waitFor(() => expect(result.current.cooldown).toBe(0), { timeout: 3000 });
  });

  it.each<[string, Reply]>([
    ["INSUFFICIENT_FUNDS", problem(422, "INSUFFICIENT_FUNDS")],
    ["VALIDATION_ERROR", problem(400, "VALIDATION_ERROR")],
    ["WAGER_NOT_COMMITTED", problem(503, "WAGER_NOT_COMMITTED")],
    ["IDEMPOTENCY_KEY_CONFLICT", problem(409, "IDEMPOTENCY_KEY_CONFLICT")],
  ])("ends the intent on %s", async (code, failure) => {
    const { fetchFn, result, refetchConfig } = await open({
      [`POST ${ROUNDS}`]: [failure, settled],
    });
    await spin(result);
    expect(result.current).toMatchObject({ phase: "ready", balance: null });
    expect(result.current.notice?.tone).toBe("danger");
    expect(refetchConfig).toHaveBeenCalledTimes(code === "VALIDATION_ERROR" ? 1 : 0);

    await spin(result);
    expect(spins(fetchFn)[1]!.key).not.toBe(spins(fetchFn)[0]!.key);
  });

  it.each<[string, Reply]>([
    ["not-found", problem(404, "GAME_NOT_FOUND")],
    ["blocked", problem(403, "GAME_ACCESS_DENIED")],
  ])("ends in %s when the server refuses the game", async (phase, failure) => {
    const { result } = await open({ [`POST ${ROUNDS}`]: [failure] });
    await spin(result);
    expect(result.current.phase).toBe(phase);
  });

  it("holds the post-wager balance while pending, until a status read settles", async () => {
    const { result } = await open({
      [`POST ${ROUNDS}`]: [ok(round("PAYOUT_PENDING"))],
      [`GET ${BY_ID}`]: ["offline", ok(round("PAYOUT_PENDING")), settled],
    });
    await spin(result);
    expect(result.current).toMatchObject({ phase: "unresolved", balance: 99 });

    await exhaust();
    await act(async () => result.current.refresh());
    expect(result.current.notice?.text).toMatch(/couldn’t refresh/);
    await act(async () => result.current.refresh());
    expect(result.current.notice?.text).toMatch(/Still settling/);
    expect(result.current.balance).toBe(99);
    await act(async () => result.current.refresh());
    expect(result.current).toMatchObject({ phase: "ready", balance: 104 });
  });

  it.each<[string, Reply]>([
    ["202", ok(round("WAGER_UNKNOWN", { steps: null, totalWin: null }), 202)],
    ["409 ROUND_IN_PROGRESS", problem(409, "ROUND_IN_PROGRESS", { roundId: "r-1" })],
  ])("reads the round by id after %s, with no second POST", async (_name, reply) => {
    const { fetchFn, result } = await open({
      [`POST ${ROUNDS}`]: [reply],
      [`GET ${BY_ID}`]: [settled],
    });
    await spin(result);
    expect(result.current).toMatchObject({ phase: "unresolved", roundId: "r-1" });
    await exhaust();
    await act(async () => result.current.refresh());
    expect(result.current.phase).toBe("ready");
    expect(spins(fetchFn)).toHaveLength(1);
  });

  it("recovers the active round after ACTIVE_ROUND_IN_PROGRESS", async () => {
    const { result } = await open({
      [`POST ${ROUNDS}`]: [problem(409, "ACTIVE_ROUND_IN_PROGRESS")],
      [`GET ${LATEST}`]: [none, ok(round("PAYOUT_PENDING"))],
    });
    await spin(result);
    expect(result.current).toMatchObject({ phase: "unresolved", balance: 99 });
    expect(result.current.notice?.text).toMatch(/already in progress/);
  });

  it("leaves the balance to the wallet for a recovered settled round", async () => {
    const { result, refetchBalance } = await open({ [`GET ${LATEST}`]: [settled] });
    expect(result.current).toMatchObject({ phase: "ready", balance: null });
    expect(refetchBalance).toHaveBeenCalled();
  });

  it("flags a round under manual review and allows a new spin", async () => {
    const review = ok(round("RECONCILIATION_REQUIRED", { steps: null }));
    const { result } = await open({ [`GET ${LATEST}`]: [review] });
    expect(result.current).toMatchObject({ phase: "ready", round: null });
    expect(result.current.notice?.text).toMatch(/manual review/);
  });

  it("stays locked until the previous-spin check succeeds", async () => {
    const { fetchFn, result } = await open({
      [`GET ${LATEST}`]: [problem(503, "SERVICE_UNAVAILABLE"), none],
    });
    expect(result.current.phase).toBe("check-failed");
    await spin(result);
    expect(spins(fetchFn)).toHaveLength(0);
    await act(async () => result.current.refresh());
    expect(result.current.phase).toBe("ready");
  });

  it("ignores a late previous-spin reply after StrictMode re-runs the check", async () => {
    let release = () => {};
    const fetchFn = serve({ [`POST ${ROUNDS}`]: ["offline", settled] });
    let checks = 0;
    vi.stubGlobal("fetch", (url: string, init?: RequestInit) =>
      url === LATEST && ++checks === 1
        ? new Promise<Response>((resolve) => {
            release = () => resolve(new Response(null, { status: 204 }));
          })
        : fetchFn(url, init),
    );
    const { result } = renderHook(() => useSpin(slotConfig, vi.fn(), vi.fn()), {
      reactStrictMode: true,
    });
    await waitFor(() => expect(result.current.phase).toBe("ready"));
    await spin(result);
    await act(async () => release());

    expect(result.current.phase).toBe("unknown");
    await spin(result);
    await act(async () => result.current.retrySpin());
    expect(spins(fetchFn)).toHaveLength(2);
    expect(spins(fetchFn)[1]).toEqual(spins(fetchFn)[0]);
  });

  it("checks once when the callbacks change on every render, and calls the latest", async () => {
    const fetchFn = serve({ [`POST ${ROUNDS}`]: [problem(400, "VALIDATION_ERROR")] });
    let renders = 0;
    const called: number[] = [];
    const { result, rerender } = renderHook(() => {
      const render = ++renders;
      return useSpin(
        slotConfig,
        () => {},
        () => called.push(render),
      );
    });
    await waitFor(() => expect(result.current.phase).toBe("ready"));
    rerender();
    rerender();
    const latestRender = renders;
    await spin(result);

    expect(fetchFn.mock.calls.filter(([url]) => url === LATEST)).toHaveLength(1);
    // The callback from the newest render ran, not the one passed at mount.
    expect(called).toHaveLength(1);
    expect(called[0]).toBeGreaterThanOrEqual(latestRender);
  });

  it("recovers from history when a retried spin is rejected as invalid", async () => {
    const { fetchFn, result, refetchConfig } = await open({
      [`POST ${ROUNDS}`]: ["offline", problem(400, "VALIDATION_ERROR")],
      [`GET ${LATEST}`]: [none, ok(round("PAYOUT_PENDING"))],
    });
    await spin(result);
    await act(async () => result.current.retrySpin());

    expect(refetchConfig).toHaveBeenCalledTimes(1);
    expect(result.current).toMatchObject({ phase: "unresolved", roundId: "r-1", balance: 99 });
    expect(result.current.notice?.text).toMatch(/Check the result/);
    expect(spins(fetchFn)).toHaveLength(2);
  });

  it("re-reads the wallet when a retried spin finds the game gone", async () => {
    const { result, refetchBalance } = await open({
      [`POST ${ROUNDS}`]: ["offline", problem(404, "GAME_NOT_FOUND")],
    });
    await spin(result);
    const changed = vi.fn();
    window.addEventListener("casino:balance-changed", changed);
    refetchBalance.mockClear();
    await act(async () => result.current.retrySpin());
    window.removeEventListener("casino:balance-changed", changed);

    expect(result.current.phase).toBe("not-found");
    expect(refetchBalance).toHaveBeenCalled();
    expect(changed).toHaveBeenCalled();
  });

  it.each<[string, Reply, Reply]>([
    ["ROUND_IN_PROGRESS", problem(409, "ROUND_IN_PROGRESS", { roundId: "r-1" }), none],
    ["INSUFFICIENT_FUNDS", problem(422, "INSUFFICIENT_FUNDS"), none],
    ["an empty history", problem(409, "IDEMPOTENCY_KEY_CONFLICT"), none],
    ["a failed history read", problem(409, "IDEMPOTENCY_KEY_CONFLICT"), "offline"],
  ])("drops the settled balance for the wallet on %s", async (_name, failure, history) => {
    const { result, refetchBalance } = await open({
      [`POST ${ROUNDS}`]: [settled, failure],
      [`GET ${LATEST}`]: [none, history],
    });
    await spin(result);
    expect(result.current.balance).toBe(104);
    const changed = vi.fn();
    window.addEventListener("casino:balance-changed", changed);
    refetchBalance.mockClear();
    await spin(result);
    window.removeEventListener("casino:balance-changed", changed);

    expect(result.current.balance).toBeNull();
    expect(refetchBalance).toHaveBeenCalled();
    expect(changed).toHaveBeenCalled();
  });

  it("ignores a status read while the spin outcome is unknown", async () => {
    const { fetchFn, result } = await open({ [`POST ${ROUNDS}`]: ["offline"] });
    await spin(result);
    const sent = fetchFn.mock.calls.length;
    await act(async () => result.current.refresh());

    expect(result.current.phase).toBe("unknown");
    expect(fetchFn.mock.calls).toHaveLength(sent);
  });

  it.each<[string, Record<string, Reply[]>]>([
    ["ready", {}],
    ["blocked", { [`POST ${ROUNDS}`]: [problem(403, "GAME_ACCESS_DENIED")] }],
    ["not-found", { [`POST ${ROUNDS}`]: [problem(404, "GAME_NOT_FOUND")] }],
  ])("ignores a status read in phase %s", async (phase, routes) => {
    const { fetchFn, result } = await open(routes);
    if (phase !== "ready") await spin(result);
    const sent = fetchFn.mock.calls.length;
    await act(async () => result.current.refresh());

    expect(result.current.phase).toBe(phase);
    expect(fetchFn.mock.calls).toHaveLength(sent);
  });

  it("drops the intent instead of retrying it under a new sign-in", async () => {
    const { fetchFn, result } = await open({ [`POST ${ROUNDS}`]: ["offline", settled] });
    await spin(result);
    replaceStoredSession({ accessToken: "b", expiresAt: Date.now() + 1000, lastLoginAt: null });
    await act(async () => result.current.retrySpin());

    expect(spins(fetchFn)).toHaveLength(1);
    expect(result.current).toMatchObject({ phase: "ready", round: null, balance: null });
    await spin(result);
    expect(spins(fetchFn)[1]!.key).not.toBe(spins(fetchFn)[0]!.key);
  });

  it.each<[string, Reply]>([
    ["reply", settled],
    ["failure", "offline"],
  ])("discards a late %s for the previous sign-in", async (_name, late) => {
    const fetchFn = serve({ [`POST ${ROUNDS}`]: [late] });
    let release = () => {};
    vi.stubGlobal("fetch", (url: string, init?: RequestInit) => {
      if (url !== ROUNDS) return fetchFn(url, init);
      const reply = fetchFn(url, init);
      return new Promise<Response>((resolve) => {
        release = () => resolve(reply);
      });
    });
    const { result } = renderHook(() => useSpin(slotConfig, vi.fn(), vi.fn()));
    await waitFor(() => expect(result.current.phase).toBe("ready"));
    await spin(result);
    replaceStoredSession({ accessToken: "b", expiresAt: Date.now() + 1000, lastLoginAt: null });
    await act(async () => release());

    await waitFor(() => expect(result.current.phase).toBe("ready"));
    expect(result.current).toMatchObject({ round: null, balance: null, notice: null });
  });

  it.each<[string, Record<string, Reply[]>]>([
    ["retry", { [`POST ${ROUNDS}`]: [limited] }],
    ["refresh", { [`GET ${LATEST}`]: [limited] }],
  ])("sends nothing on %s during the Retry-After countdown", async (action, routes) => {
    const { fetchFn, result } = await open(routes);
    if (action === "retry") await spin(result);
    const sent = fetchFn.mock.calls.length;
    await act(async () =>
      action === "retry" ? result.current.retrySpin() : result.current.refresh(),
    );

    expect(result.current.cooldown).toBeGreaterThan(0);
    expect(fetchFn.mock.calls).toHaveLength(sent);
  });

  it("goes back to the latest check when the round cannot be found", async () => {
    const { result } = await open({
      [`POST ${ROUNDS}`]: [ok(round("PAYOUT_PENDING"))],
      [`GET ${BY_ID}`]: [problem(404, "ROUND_NOT_FOUND")],
    });
    await spin(result);
    await exhaust();
    await act(async () => result.current.refresh());
    expect(result.current.phase).toBe("check-failed");
  });

  const excluded = problem(403, "SELF_EXCLUDED");

  it.each<[string, Record<string, Reply[]>]>([
    ["the spin", { [`POST ${ROUNDS}`]: [excluded] }],
    ["the previous-spin check", { [`GET ${LATEST}`]: [excluded] }],
  ])("starts no request after 403 SELF_EXCLUDED on %s", async (refused, routes) => {
    const fetchFn = serve(routes);
    const refetchBalance = vi.fn();
    const changed = vi.fn();
    window.addEventListener("casino:balance-changed", changed);
    const { result } = renderHook(() => useSpin(slotConfig, refetchBalance, vi.fn()));
    if (refused === "the spin") {
      await waitFor(() => expect(result.current.phase).toBe("ready"));
      changed.mockClear();
      refetchBalance.mockClear();
      await spin(result);
    }
    await waitFor(() => expect(getExcluded()).toBe(true));
    await act(async () => {});
    window.removeEventListener("casino:balance-changed", changed);

    expect(fetchFn).toHaveBeenCalledTimes(refused === "the spin" ? 2 : 1);
    expect(refetchBalance).not.toHaveBeenCalled();
    expect(changed).not.toHaveBeenCalled();
  });

  it.each<[string, Reply]>([
    ["settles", settled],
    ["needs a history read", problem(409, "ACTIVE_ROUND_IN_PROGRESS")],
  ])("starts no request when the spin %s after unmount", async (_name, late) => {
    const fetchFn = serve({ [`POST ${ROUNDS}`]: [late] });
    let release = () => {};
    vi.stubGlobal("fetch", (url: string, init?: RequestInit) => {
      const reply = fetchFn(url, init);
      if (url !== ROUNDS) return reply;
      return new Promise<Response>((resolve) => {
        release = () => resolve(reply);
      });
    });
    const refetchBalance = vi.fn();
    const { result, unmount } = renderHook(() => useSpin(slotConfig, refetchBalance, vi.fn()), {
      reactStrictMode: true,
    });
    await waitFor(() => expect(result.current.phase).toBe("ready"));
    await spin(result);
    const sent = fetchFn.mock.calls.length;
    refetchBalance.mockClear();
    const changed = vi.fn();
    window.addEventListener("casino:balance-changed", changed);
    unmount();
    await act(async () => release());
    window.removeEventListener("casino:balance-changed", changed);

    expect(fetchFn).toHaveBeenCalledTimes(sent);
    expect(changed).toHaveBeenCalledOnce(); // the header still re-reads the wallet
    expect(refetchBalance).not.toHaveBeenCalled();
  });

  it("clears only a bet problem on a bet change", async () => {
    const { result } = await open({
      [`POST ${ROUNDS}`]: [problem(422, "INSUFFICIENT_FUNDS"), "offline"],
    });
    await spin(result);
    act(() => result.current.changeBet());
    expect(result.current.notice).toBeNull();

    await spin(result);
    act(() => result.current.changeBet());
    expect(result.current.notice?.text).toMatch(/will not spin twice/);
  });

  /** Holds the next reply for `path` until `release()`; other requests pass through. */
  function hold(path: string, routes: Record<string, Reply[]>) {
    const fetchFn = serve(routes);
    let release = () => {};
    let held = false;
    vi.stubGlobal("fetch", (url: string, init?: RequestInit) => {
      const reply = fetchFn(url, init);
      if (url !== path || held) return reply;
      held = true;
      return new Promise<Response>((resolve) => {
        release = () => resolve(reply);
      });
    });
    return { fetchFn, release: () => act(async () => release()) };
  }
  const newSignIn = () =>
    replaceStoredSession({ accessToken: "b", expiresAt: Date.now() + 1000, lastLoginAt: null });

  it.each<[string, string, Reply]>([
    ["reply", "unmount", settled],
    ["failure", "unmount", limited],
    ["reply", "wipe", settled],
    ["failure", "wipe", limited],
  ])("discards a late status %s after %s", async (_name, end, late) => {
    const { fetchFn, release } = hold(BY_ID, {
      [`GET ${LATEST}`]: [ok(round("PAYOUT_PENDING"))],
      [`GET ${BY_ID}`]: [late],
    });
    const refetchBalance = vi.fn();
    const { result, unmount } = renderHook(() => useSpin(slotConfig, refetchBalance, vi.fn()));
    await waitFor(() => expect(result.current.phase).toBe("unresolved"));
    await exhaust();
    await act(async () => result.current.refresh());
    const sent = fetchFn.mock.calls.length;
    refetchBalance.mockClear();
    const changed = vi.fn();
    window.addEventListener("casino:balance-changed", changed);
    if (end === "unmount") unmount();
    else wipeSession(false);
    await release();
    window.removeEventListener("casino:balance-changed", changed);

    expect(result.current).toMatchObject({ phase: "unresolved", balance: 99, cooldown: 0 });
    expect(fetchFn).toHaveBeenCalledTimes(sent);
    expect(refetchBalance).not.toHaveBeenCalled();
    expect(changed).not.toHaveBeenCalled();
  });

  it.each<[string, Reply]>([
    ["reply", ok(round("PAYOUT_PENDING"))],
    ["failure", limited],
  ])("checks again when a previous-spin %s arrives under a new sign-in", async (_name, late) => {
    const { fetchFn, release } = hold(LATEST, { [`GET ${LATEST}`]: [late, none] });
    const { result } = renderHook(() => useSpin(slotConfig, vi.fn(), vi.fn()));
    newSignIn();
    await release();

    await waitFor(() => expect(result.current.phase).toBe("ready"));
    expect(result.current).toMatchObject({ round: null, notice: null, cooldown: 0 });
    expect(fetchFn).toHaveBeenCalledTimes(2);
  });

  it.each<[string, Reply]>([
    ["reply", settled],
    ["failure", limited],
  ])("discards a late status %s under a new sign-in and checks again", async (_name, late) => {
    const { release } = hold(BY_ID, {
      [`GET ${LATEST}`]: [ok(round("PAYOUT_PENDING")), none],
      [`GET ${BY_ID}`]: [late],
    });
    const { result } = renderHook(() => useSpin(slotConfig, vi.fn(), vi.fn()));
    await waitFor(() => expect(result.current.phase).toBe("unresolved"));
    await exhaust();
    await act(async () => result.current.refresh());
    newSignIn();
    await release();

    await waitFor(() => expect(result.current.phase).toBe("ready"));
    expect(result.current).toMatchObject({
      round: null,
      balance: null,
      notice: null,
      cooldown: 0,
      refreshing: false,
    });
  });

  it("keeps a recovered INITIATED round marked recovered once it settles", async () => {
    const { result } = await open({
      [`GET ${LATEST}`]: [ok(round("INITIATED", { steps: null, totalWin: null }))],
      [`GET ${BY_ID}`]: [settled],
    });
    expect(result.current).toMatchObject({ phase: "unresolved", round: null });
    await exhaust();
    await act(async () => result.current.refresh());
    expect(result.current).toMatchObject({ phase: "ready", source: "recovered" });
  });

  it("marks how a round arrived", async () => {
    const { result } = await open({
      [`GET ${LATEST}`]: [ok(round("PAYOUT_PENDING"))],
      [`GET ${BY_ID}`]: [settled],
      [`POST ${ROUNDS}`]: [settled],
    });
    expect(result.current.source).toBe("recovered");
    await exhaust();
    await act(async () => result.current.refresh());
    expect(result.current.source).toBe("payout");
    await spin(result);
    expect(result.current.source).toBe("spin");
  });
});
