import { act, fireEvent, renderHook, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { replaceStoredSession, wipeSession } from "../../auth/sessionStore";
import { renderRouter } from "../../test/renderRouter";
import { slotConfig } from "../../test/slotTestData";
import { useSpin } from "./useSpin";

const BASE = "/v1/slots/classic-3reel";
const ROUNDS = `${BASE}/rounds`;
const LATEST = `${ROUNDS}/latest`;
const BY_ID = `${ROUNDS}/r-1`;

type Reply = { status: number; body?: unknown; headers?: Record<string, string> } | "hang";

const ok = (body: unknown, status = 200, headers?: Record<string, string>): Reply => ({
  status,
  body,
  headers,
});
const none: Reply = { status: 204 };
const problem = (status: number, errorCode: string, extra: object = {}, after?: number): Reply => ({
  status,
  body: { errorCode, ...extra },
  headers: after ? { "Retry-After": String(after) } : undefined,
});
const round = (status: string, extra: object = {}) => ({
  roundId: "r-1",
  status,
  totalWin: 5,
  balanceAfterWager: 99,
  balanceAfterPayout: status === "SETTLED" ? 104 : null,
  currency: "PLAY",
  steps: [
    { type: "SPIN_LAND", grid: Array(3).fill(["LEMON", "CHERRY", "LEMON"]) },
    { type: "ROUND_COMPLETE", totalWinMinorUnits: 500 },
  ],
  ...extra,
});
const pending = ok(round("PAYOUT_PENDING"));
const settled = ok(round("SETTLED"));
const initiated = ok(round("INITIATED", { steps: null, totalWin: null, balanceAfterWager: null }));
const inProgress = (after?: number) => problem(409, "ROUND_IN_PROGRESS", { roundId: "r-1" }, after);

let started = 0;
/** Seconds since the test started at which each status read was sent. */
let readAt: number[] = [];
let signals: AbortSignal[] = [];

/** Replies per `METHOD path`, in order; the last reply repeats. */
function serve(routes: Record<string, Reply[]>) {
  const replies: Record<string, Reply[]> = {
    "POST /v1/auth/refresh": [ok({ accessToken: "a", expiresInSeconds: 900 })],
    [`GET ${BASE}/config`]: [ok(slotConfig)],
    [`GET ${LATEST}`]: [none],
    "GET /v1/wallets/me": [ok({ balance: 100, currency: "PLAY" })],
    ...routes,
  };
  const fn = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>((url, init) => {
    if (url === BY_ID) readAt.push((Date.now() - started) / 1000);
    if (init?.signal) signals.push(init.signal);
    const queue = replies[`${init?.method} ${url}`] ?? [problem(404, "UNKNOWN")];
    const reply = queue.length > 1 ? queue.shift()! : queue[0]!;
    if (reply === "hang") return new Promise<Response>(() => {});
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

const pass = (seconds: number) => act(() => vi.advanceTimersByTimeAsync(seconds * 1000));
const posts = (fn: ReturnType<typeof serve>) =>
  fn.mock.calls.filter(([, init]) => init?.method === "POST");

async function open(routes: Record<string, Reply[]>, reactStrictMode = false) {
  const fetchFn = serve(routes);
  const refetchBalance = vi.fn();
  const view = renderHook(() => useSpin(slotConfig, refetchBalance, vi.fn()), { reactStrictMode });
  await pass(0);
  return { ...view, fetchFn, refetchBalance };
}

/** Spins at second 0 and clears what the mount and the spin called. */
async function spin(post: Reply, reads: Reply[]) {
  const game = await open({ [`POST ${ROUNDS}`]: [post], [`GET ${BY_ID}`]: reads });
  await act(async () => game.result.current.spin(20));
  game.refetchBalance.mockClear();
  return game;
}

const changed = vi.fn();

beforeEach(() => {
  vi.useFakeTimers();
  started = Date.now();
  readAt = [];
  signals = [];
  changed.mockClear();
  // A wipe only notifies subscribers when there is a session to lose.
  replaceStoredSession({ accessToken: "a", expiresAt: started + 900_000, lastLoginAt: null });
  window.addEventListener("casino:balance-changed", changed);
});
afterEach(() => {
  window.removeEventListener("casino:balance-changed", changed);
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("settlement polling", () => {
  it("backs off, stops inside the 60s budget and never posts again", async () => {
    const { result, fetchFn, refetchBalance } = await spin(pending, [pending]);
    changed.mockClear();
    await pass(56);
    expect(result.current.exhausted).toBe(false);
    await pass(1);
    expect(result.current).toMatchObject({ phase: "unresolved", exhausted: true, balance: 99 });
    await pass(120);

    expect(readAt).toEqual([1, 3, 7, 12, 17, 22, 27, 32, 37, 42, 47, 52, 57]);
    expect(posts(fetchFn)).toHaveLength(1);
    // Unchanged answers leave the wallet alone.
    expect(changed).not.toHaveBeenCalled();
    expect(refetchBalance).not.toHaveBeenCalled();
  });

  it("keeps one loop under StrictMode for a recovered pending round", async () => {
    await open({ [`GET ${LATEST}`]: [pending], [`GET ${BY_ID}`]: [pending] }, true);
    await pass(7);
    expect(readAt).toEqual([1, 3, 7]);
  });

  it("shows the settled balance, re-reads the wallet and stops", async () => {
    const { result, refetchBalance } = await spin(pending, [pending, settled]);
    changed.mockClear();
    await pass(3);
    expect(result.current).toMatchObject({ phase: "ready", balance: 104, source: "payout" });
    expect(refetchBalance).toHaveBeenCalledOnce();
    expect(changed).toHaveBeenCalledOnce();
    await pass(60);
    expect(readAt).toEqual([1, 3]);
  });

  it.each<[string, Reply]>([
    ["202", ok(round("WAGER_UNKNOWN", { steps: null }), 202, { "Retry-After": "10" })],
    ["409 ROUND_IN_PROGRESS", inProgress(10)],
  ])("waits for Retry-After on %s", async (_name, post) => {
    const { result } = await spin(post, [settled]);
    await pass(9);
    expect(readAt).toEqual([]);
    await pass(1);
    expect(result.current).toMatchObject({ phase: "ready", source: "spin" });
  });

  it("keeps the round pending across failed reads and honours a 429's Retry-After", async () => {
    const { result } = await spin(inProgress(), [
      problem(503, "SERVICE_UNAVAILABLE"),
      problem(429, "RATE_LIMIT_EXCEEDED", {}, 9),
      ok({ nonsense: true }),
      settled,
    ]);
    await pass(12);
    expect(result.current).toMatchObject({ phase: "unresolved", notice: null, cooldown: 0 });
    await pass(5);
    expect(readAt).toEqual([1, 3, 12, 17]);
    expect(result.current.phase).toBe("ready");
  });

  it("is exhausted at once when Retry-After passes the budget", async () => {
    const { result } = await spin(inProgress(61), [settled]);
    expect(result.current.exhausted).toBe(true);
    await pass(120);
    expect(readAt).toEqual([]);
  });

  it("keeps one budget when an unresolved round becomes payout pending", async () => {
    const { result } = await spin(inProgress(), [initiated, initiated, pending]);
    await pass(7);
    expect(result.current.round?.status).toBe("PAYOUT_PENDING");
    await pass(50);
    expect(result.current.exhausted).toBe(true);
    expect(readAt.at(-1)).toBe(57);
  });

  it.each<[string, Reply]>([
    ["ready", ok(round("FAILED"))],
    ["ready", ok(round("RECONCILIATION_REQUIRED"))],
    ["check-failed", problem(404, "ROUND_NOT_FOUND")],
    ["not-found", problem(404, "GAME_NOT_FOUND")],
    ["blocked", problem(403, "GAME_ACCESS_DENIED")],
  ])("stops in %s on a final answer (%#)", async (phase, reply) => {
    const { result, refetchBalance } = await spin(pending, [reply]);
    changed.mockClear();
    await pass(60);
    expect(result.current.phase).toBe(phase);
    expect(readAt).toEqual([1]);
    expect(refetchBalance).toHaveBeenCalledOnce();
    expect(changed).toHaveBeenCalledOnce();
  });

  it.each([503, 429])("stops on a 401 when the token refresh fails with %s", async (status) => {
    const { result, fetchFn } = await open({
      "POST /v1/auth/refresh": [problem(status, "UNAVAILABLE", {}, 90)],
      [`POST ${ROUNDS}`]: [pending],
      [`GET ${BY_ID}`]: [problem(401, "UNAUTHORIZED")],
    });
    await act(async () => result.current.spin(20));
    await pass(1);
    expect(result.current).toMatchObject({ phase: "unresolved", exhausted: true, cooldown: 0 });
    await pass(120);

    expect(readAt).toEqual([1]);
    expect(posts(fetchFn).filter(([url]) => url === "/v1/auth/refresh")).toHaveLength(1);
  });

  it("holds Refresh Status for the Retry-After of a 429 that spends the budget", async () => {
    const { result } = await spin(pending, [problem(429, "RATE_LIMIT_EXCEEDED", {}, 90), settled]);
    await pass(1);
    expect(result.current).toMatchObject({ exhausted: true, cooldown: 90 });
    expect(result.current.notice).toMatchObject({ wait: true });
    await act(async () => result.current.refresh());
    expect(readAt).toEqual([1]);

    // One countdown tick per render.
    for (let second = 0; second < 90; second++) await pass(1);
    await act(async () => result.current.refresh());
    expect(result.current.phase).toBe("ready");
  });

  it("gives up on a read that never answers when the budget ends", async () => {
    const { result } = await spin(pending, ["hang"]);
    await pass(60);
    expect(result.current.exhausted).toBe(true);
    expect(signals.at(-1)!.aborted).toBe(true);
    expect(readAt).toEqual([1]);
  });

  it("reads once per Refresh Status after exhaustion, without restarting the loop", async () => {
    const { result, fetchFn, refetchBalance } = await spin(pending, ["hang", pending, settled]);
    await act(async () => result.current.refresh()); // not offered while polling
    await pass(60);
    await act(async () => result.current.refresh());
    expect(result.current).toMatchObject({ phase: "unresolved", exhausted: true });
    await pass(60);
    expect(readAt).toEqual([1, 60]);
    await act(async () => result.current.refresh());
    expect(result.current).toMatchObject({ phase: "ready", exhausted: false, balance: 104 });
    expect(refetchBalance).toHaveBeenCalled();
    expect(posts(fetchFn)).toHaveLength(1);
  });

  const teardowns: [string, (unmount: () => void) => void][] = [
    ["unmount", (unmount) => unmount()],
    ["a session wipe", () => wipeSession(false)],
    [
      "a new sign-in",
      () => replaceStoredSession({ accessToken: "b", expiresAt: 0, lastLoginAt: null }),
    ],
  ];

  it.each(teardowns)("sends nothing more after %s between reads", async (_name, end) => {
    const { fetchFn, unmount } = await spin(pending, [pending]);
    await pass(1);
    const sent = fetchFn.mock.calls.length;
    changed.mockClear();
    act(() => end(unmount));
    await pass(120);
    expect(fetchFn).toHaveBeenCalledTimes(sent);
    expect(changed).not.toHaveBeenCalled();
    expect(vi.getTimerCount()).toBe(0);
  });

  it.each(teardowns)("aborts a status read in flight on %s", async (_name, end) => {
    const { unmount } = await spin(pending, ["hang"]);
    await pass(1);
    expect(signals.at(-1)!.aborted).toBe(false);
    act(() => end(unmount));
    expect(signals.at(-1)!.aborted).toBe(true);
    expect(vi.getTimerCount()).toBe(0);
  });

  /** The lazy route loads in real time, so these clocks also advance by themselves. */
  function renderPage() {
    vi.useRealTimers();
    vi.useFakeTimers({ shouldAdvanceTime: true });
    renderRouter("/games/slots/classic-3reel");
  }

  it("aborts the config, wallet and previous-spin reads as the session is wiped", async () => {
    serve({ [`GET ${BASE}/config`]: ["hang"], "GET /v1/wallets/me": ["hang"] });
    renderPage();
    await vi.waitFor(() => expect(signals.length).toBeGreaterThan(1));
    const page = [...signals];
    expect(page.some((signal) => !signal.aborted)).toBe(true);
    let aborted = false;
    await act(async () => {
      wipeSession(false);
      aborted = page.every((signal) => signal.aborted);
    });
    expect(aborted).toBe(true);
  });

  const polite = () => document.querySelector('p.sr-only[aria-live="polite"]')!;

  it.each<[string, Reply, string, string]>([
    [
      "a pending payout",
      pending,
      "Total win 5.00 PLAY. Payout settling. Balance 99.00 PLAY.",
      "Settlement is taking longer than usual — your win is saved. Refresh status or check Wallet shortly.",
    ],
    [
      "an unresolved round",
      initiated,
      "Completing previous spin. Spin is disabled until it finishes.",
      "This spin is still confirming. Refresh status or check Wallet shortly.",
    ],
  ])("announces %s once, then the exhausted banner once", async (_n, latest, first, last) => {
    serve({ [`GET ${LATEST}`]: [latest], [`GET ${BY_ID}`]: [latest] });
    renderPage();
    await vi.waitFor(() => expect(polite()?.textContent).toBe(first));
    expect(screen.queryByRole("button", { name: "Refresh Status" })).not.toBeInTheDocument();

    const spoken: string[] = [];
    const observer = new MutationObserver(() => spoken.push(polite().textContent!));
    observer.observe(polite(), { childList: true, characterData: true, subtree: true });
    await pass(60);
    observer.disconnect();

    expect(spoken).toEqual([last]);
    const banner = screen.getByRole("group", { name: "Spin status" });
    expect(banner).toHaveTextContent(last);
    expect(banner).not.toHaveAttribute("aria-live");
    expect(screen.getByRole("button", { name: "Refresh Status" })).toBeEnabled();
  });

  it("announces a Refresh Status that leaves an unresolved round unchanged", async () => {
    serve({ [`GET ${LATEST}`]: [initiated], [`GET ${BY_ID}`]: [initiated] });
    renderPage();
    await vi.waitFor(() => expect(polite()?.textContent).toMatch(/Completing previous spin/));
    await pass(60);
    const last = polite().textContent;

    const spoken: string[] = [];
    const observer = new MutationObserver(() => spoken.push(polite().textContent!));
    observer.observe(polite(), { childList: true, characterData: true, subtree: true });
    await act(async () => {
      fireEvent.click(screen.getByRole("button", { name: "Refresh Status" }));
    });
    await pass(0);
    observer.disconnect();

    expect(spoken.at(-1)).toBe(last);
    expect(spoken).toContain("");
  });

  it("never shows the pre-wager balance again after a final status answer", async () => {
    const replies: Record<string, Reply[]> = {
      "GET /v1/wallets/me": [ok({ balance: 100, currency: "PLAY" })],
      [`POST ${ROUNDS}`]: [pending],
      [`GET ${BY_ID}`]: [problem(404, "ROUND_NOT_FOUND")],
    };
    serve(replies);
    renderPage();
    const balance = () => screen.getByText("Balance", { selector: "dt" }).nextElementSibling!;
    await vi.waitFor(() => expect(balance()).toHaveTextContent("100.00 PLAY"));
    // The wager leaves 99 in the wallet. `serve` reads this entry on each request.
    replies["GET /v1/wallets/me"]![0] = ok({ balance: 99, currency: "PLAY" });
    await act(async () => {
      fireEvent.click(screen.getByRole("button", { name: /^Spin, total bet/ }));
    });
    await vi.waitFor(() => expect(balance()).toHaveTextContent("99.00 PLAY"));

    const shown: string[] = [];
    const observer = new MutationObserver(() => shown.push(balance().textContent!));
    observer.observe(balance(), { childList: true, characterData: true, subtree: true });
    await pass(2);
    observer.disconnect();

    expect(balance()).toHaveTextContent("99.00 PLAY");
    expect(shown).not.toContain("100.00 PLAY");
  });
});
