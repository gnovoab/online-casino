import { act, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { replaceStoredSession, wipeSession } from "../../auth/sessionStore";
import { renderRouter } from "../../test/renderRouter";
import { slotConfig } from "../../test/slotTestData";

const BASE = "/v1/slots/classic-3reel";
const ROUNDS = `${BASE}/rounds`;
const LATEST = `${ROUNDS}/latest`;
const BY_ID = `${ROUNDS}/r-1`;

type Reply = { status: number; body?: unknown; headers?: Record<string, string> } | "offline";

const ok = (body: unknown, status = 200): Reply => ({ status, body });
const problem = (status: number, errorCode: string, extra: object = {}): Reply => ({
  status,
  body: { errorCode, ...extra },
});

const grid = [
  ["LEMON", "CHERRY", "LEMON"],
  ["LEMON", "CHERRY", "LEMON"],
  ["CHERRY", "CHERRY", "LEMON"],
];
const win = {
  type: "PAYLINE_WIN",
  paylineId: "line-1",
  symbolId: "CHERRY",
  matchCount: 3,
  lineWinMinorUnits: 500,
};
const round = (status: string, extra: object = {}) => ({
  roundId: "r-1",
  status,
  totalWin: 5,
  balanceAfterWager: 99,
  balanceAfterPayout: status === "SETTLED" ? 104 : null,
  currency: "PLAY",
  steps: [{ type: "SPIN_LAND", grid }, win, { type: "ROUND_COMPLETE", totalWinMinorUnits: 500 }],
  ...extra,
});
const unresolved = round("WAGER_UNKNOWN", {
  totalWin: null,
  balanceAfterWager: null,
  steps: null,
});

/** Replies per `METHOD path`, in order; the last reply repeats. */
function serve(routes: Record<string, Reply[]> = {}) {
  const replies: Record<string, Reply[]> = {
    "POST /v1/auth/refresh": [ok({ accessToken: "a", expiresInSeconds: 900 })],
    [`GET ${BASE}/config`]: [ok(slotConfig)],
    [`GET ${LATEST}`]: [{ status: 204 }],
    "GET /v1/wallets/me": [ok({ balance: 100, currency: "PLAY" })],
    ...routes,
  };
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

const button = (name: RegExp | string) => screen.findByRole("button", { name });
const spinButton = () => button(/^Spin, total bet/);
const balance = () => screen.getByText("Balance").nextElementSibling!;
const text = (value: RegExp | string) => screen.findAllByText(value);

async function open(routes: Record<string, Reply[]> = {}) {
  const fetchFn = serve(routes);
  renderRouter("/games/slots/classic-3reel");
  await screen.findByRole("heading", { level: 1, name: "Classic 3-Reel" });
  return { fetchFn, user: userEvent.setup() };
}

/** Opens the game and spins once the button is enabled. */
async function spin(routes: Record<string, Reply[]>) {
  const game = await open(routes);
  const target = await spinButton();
  await waitFor(() => expect(target).toBeEnabled());
  await game.user.click(target);
  return game;
}

beforeEach(() => wipeSession(false));
afterEach(() => vi.unstubAllGlobals());

describe("slot spin", () => {
  it("sends the bet only, then shows the server's grid, wins and balance", async () => {
    const { fetchFn, user } = await open({ [`POST ${ROUNDS}`]: [ok(round("SETTLED"))] });
    expect(await text("Ready to spin.")).not.toHaveLength(0);
    await user.click(await button("Increase bet"));
    await user.click(await button("Spin, total bet 2.50 PLAY"));

    expect(await text("Total win: 5.00 PLAY")).toHaveLength(1);
    expect(screen.getByText("Line 1: Cherry ×3 — 5.00 PLAY")).toBeInTheDocument();
    expect(screen.getAllByText("WIN 1")).toHaveLength(3);
    expect(balance()).toHaveTextContent("104.00 PLAY");
    expect(spins(fetchFn)).toEqual([
      { key: expect.stringMatching(/^[\w-]{8,128}$/), body: '{"coinValueMinorUnits":50}' },
    ]);
  });

  it("sends one request for repeated clicks and locks the bet in flight", async () => {
    const fetchFn = serve();
    vi.stubGlobal("fetch", (url: string, init?: RequestInit) =>
      url === ROUNDS ? (fetchFn(url, init), new Promise(() => {})) : fetchFn(url, init),
    );
    renderRouter("/games/slots/classic-3reel");
    const user = userEvent.setup();
    const target = await spinButton();
    await waitFor(() => expect(target).toBeEnabled());
    await user.dblClick(target);

    expect(await button("Spinning…")).toBeDisabled();
    expect(screen.getByRole("button", { name: "Decrease bet" })).toBeDisabled();
    expect(spins(fetchFn)).toHaveLength(1);
  });

  it("uses a new key for each new spin", async () => {
    const { fetchFn, user } = await spin({ [`POST ${ROUNDS}`]: [ok(round("SETTLED"))] });
    await text("Total win: 5.00 PLAY");
    await user.click(await spinButton());
    await waitFor(() => expect(spins(fetchFn)).toHaveLength(2));
    expect(spins(fetchFn)[0]!.key).not.toBe(spins(fetchFn)[1]!.key);
  });

  it.each<[string, Reply]>([
    ["the network fails", "offline"],
    ["the service is unavailable", problem(503, "SERVICE_UNAVAILABLE")],
    ["the reply is unreadable", ok(round("SETTLED", { steps: null }))],
  ])("retries with the same key and body when %s", async (_name, failure) => {
    const { fetchFn, user } = await spin({ [`POST ${ROUNDS}`]: [failure, ok(round("SETTLED"))] });
    await text(/Retry is safe and will not spin twice/);
    expect(await spinButton()).toBeDisabled();
    expect(screen.getByRole("button", { name: "Increase bet" })).toBeDisabled();
    expect(balance()).toHaveTextContent("100.00 PLAY");

    await user.click(screen.getByRole("button", { name: "Retry" }));
    await text("Total win: 5.00 PLAY");
    expect(spins(fetchFn)[1]).toEqual(spins(fetchFn)[0]);
  });

  it("holds Retry for Retry-After on 429", async () => {
    const limited: Reply = {
      status: 429,
      body: { errorCode: "RATE_LIMIT_EXCEEDED" },
      headers: { "Retry-After": "1" },
    };
    await spin({ [`POST ${ROUNDS}`]: [limited] });
    expect(await text(/Too many spins right now. Please wait 1 second/)).not.toHaveLength(0);
    const retry = screen.getByRole("button", { name: "Retry" });
    expect(retry).toBeDisabled();
    await waitFor(() => expect(retry).toBeEnabled(), { timeout: 3000 });
  });

  it("offers the wallet on insufficient funds and leaves the balance alone", async () => {
    await spin({ [`POST ${ROUNDS}`]: [problem(422, "INSUFFICIENT_FUNDS")] });
    expect(await screen.findByRole("link", { name: "Go to Wallet" })).toHaveAttribute(
      "href",
      "/wallet",
    );
    expect(balance()).toHaveTextContent("100.00 PLAY");
    expect(await spinButton()).toBeEnabled();
    expect(screen.getByRole("button", { name: "Decrease bet" })).toBeEnabled();
  });

  it.each([
    [problem(503, "WAGER_NOT_COMMITTED"), /No PLAY credits were charged/],
    [problem(400, "VALIDATION_ERROR"), /bet isn’t available/],
    [problem(409, "IDEMPOTENCY_KEY_CONFLICT"), /Check the result before spinning again/],
  ])("ends the intent on a terminal answer (%#)", async (failure, message) => {
    const { fetchFn, user } = await spin({ [`POST ${ROUNDS}`]: [failure, ok(round("SETTLED"))] });
    await text(message);
    await waitFor(async () => expect(await spinButton()).toBeEnabled());
    await user.click(await spinButton());
    await text("Total win: 5.00 PLAY");
    expect(spins(fetchFn)[1]!.key).not.toBe(spins(fetchFn)[0]!.key);
  });

  it.each([
    [problem(404, "GAME_NOT_FOUND"), "Game Not Found"],
    [problem(403, "GAME_ACCESS_DENIED"), "You can’t play this game right now."],
    [problem(403, "SELF_EXCLUDED"), /self-exclusion|Responsible/i],
  ])("stops play when the server refuses it (%#)", async (failure, message) => {
    await spin({ [`POST ${ROUNDS}`]: [failure] });
    expect(await text(message)).not.toHaveLength(0);
    expect(screen.queryByRole("button", { name: "Retry" })).not.toBeInTheDocument();
  });

  it("never adds a pending win to the balance and settles on Refresh Status", async () => {
    const { user } = await spin({
      [`POST ${ROUNDS}`]: [ok(round("PAYOUT_PENDING"))],
      [`GET ${BY_ID}`]: ["offline", ok(round("PAYOUT_PENDING")), ok(round("SETTLED"))],
    });
    await text(/Payout settling… Your win is saved/);
    expect(balance()).toHaveTextContent("99.00 PLAY");
    expect(await spinButton()).toBeDisabled();

    const refresh = () => user.click(screen.getByRole("button", { name: "Refresh Status" }));
    await refresh();
    await text(/couldn’t refresh the status/);
    await refresh();
    await text(/Still settling/);
    await refresh();
    await waitFor(() => expect(balance()).toHaveTextContent("104.00 PLAY"));
    expect(await spinButton()).toBeEnabled();
  });

  it.each<[string, Reply]>([
    ["202", ok(unresolved, 202)],
    ["409 ROUND_IN_PROGRESS", problem(409, "ROUND_IN_PROGRESS", { roundId: "r-1" })],
  ])("reads the round by id after %s, with no second POST", async (_name, reply) => {
    const { fetchFn, user } = await spin({
      [`POST ${ROUNDS}`]: [reply],
      [`GET ${BY_ID}`]: [ok(round("SETTLED"))],
    });
    await text("Completing previous spin…");
    expect(await spinButton()).toBeDisabled();
    await user.click(screen.getByRole("button", { name: "Refresh Status" }));
    await text("Total win: 5.00 PLAY");
    expect(spins(fetchFn)).toHaveLength(1);
  });

  it("recovers the active round after ACTIVE_ROUND_IN_PROGRESS", async () => {
    await spin({
      [`POST ${ROUNDS}`]: [problem(409, "ACTIVE_ROUND_IN_PROGRESS")],
      [`GET ${LATEST}`]: [{ status: 204 }, ok(round("PAYOUT_PENDING"))],
    });
    await text(/An active spin is already in progress/);
    expect(await text(/Payout settling…/)).not.toHaveLength(0);
    expect(await spinButton()).toBeDisabled();
  });

  it("shows a recovered settled round against the wallet balance", async () => {
    await open({
      [`GET ${LATEST}`]: [ok(round("SETTLED", { totalWin: 0, balanceAfterPayout: 7 }))],
    });
    expect(await text(/No win this spin/)).not.toHaveLength(0);
    await waitFor(() => expect(balance()).toHaveTextContent("100.00 PLAY"));
  });

  it("flags a round under manual review and allows a new spin", async () => {
    await open({ [`GET ${LATEST}`]: [ok(round("RECONCILIATION_REQUIRED"))] });
    await text(/needs a manual review/);
    expect(await spinButton()).toBeEnabled();
  });

  it("keeps Spin locked until the previous-spin check succeeds", async () => {
    const { user } = await open({
      [`GET ${LATEST}`]: [problem(503, "SERVICE_UNAVAILABLE"), { status: 204 }],
    });
    await text(/couldn’t check your previous spin/);
    expect(await spinButton()).toBeDisabled();
    await user.click(screen.getByRole("button", { name: "Refresh Status" }));
    await waitFor(async () => expect(await spinButton()).toBeEnabled());
  });

  const signInAsB = () =>
    act(async () =>
      replaceStoredSession({ accessToken: "b", expiresAt: Date.now() + 60_000, lastLoginAt: null }),
    );
  const sentAsB = (fn: ReturnType<typeof serve>) =>
    fn.mock.calls.filter(
      ([url, init]) =>
        url === ROUNDS &&
        init?.method === "POST" &&
        (init.headers as Record<string, string>).Authorization === "Bearer b",
    );
  const walletOf = (amount: number) => ok({ balance: amount, currency: "PLAY" });

  it("never retries player A's spin under player B", async () => {
    const { fetchFn, user } = await spin({ [`POST ${ROUNDS}`]: ["offline", ok(round("SETTLED"))] });
    await text(/Retry is safe/);
    await signInAsB();

    await waitFor(async () => expect(await spinButton()).toBeEnabled());
    expect(screen.queryByRole("button", { name: "Retry" })).not.toBeInTheDocument();
    expect(screen.queryByText(/Retry is safe/)).not.toBeInTheDocument();
    expect(spins(fetchFn)).toHaveLength(1);
    expect(sentAsB(fetchFn)).toHaveLength(0);

    await user.click(await spinButton());
    await waitFor(() => expect(sentAsB(fetchFn)).toHaveLength(1));
    expect(spins(fetchFn)[1]!.key).not.toBe(spins(fetchFn)[0]!.key);
  });

  it("shows none of player A's round or balance to player B", async () => {
    // Header and page each read the wallet on mount and after the previous-spin check.
    const a = walletOf(100);
    const { fetchFn } = await spin({
      [`POST ${ROUNDS}`]: [ok(round("SETTLED"))],
      "GET /v1/wallets/me": [a, a, a, a, a, walletOf(7)],
    });
    await text("Total win: 5.00 PLAY");
    expect(balance()).toHaveTextContent("104.00 PLAY");
    await signInAsB();

    await waitFor(() => expect(balance()).toHaveTextContent("7.00 PLAY"));
    expect(screen.queryByText("Total win: 5.00 PLAY")).not.toBeInTheDocument();
    expect(screen.queryByText(/104\.00 PLAY/)).not.toBeInTheDocument();
    expect(sentAsB(fetchFn)).toHaveLength(0);
  });

  it("shows loading, not the old balance, while the wallet is re-read", async () => {
    const fetchFn = serve({ [`POST ${ROUNDS}`]: [problem(422, "INSUFFICIENT_FUNDS")] });
    let hold = false;
    vi.stubGlobal("fetch", (url: string, init?: RequestInit) =>
      hold && url === "/v1/wallets/me" ? new Promise(() => {}) : fetchFn(url, init),
    );
    renderRouter("/games/slots/classic-3reel");
    const target = await spinButton();
    await waitFor(() => expect(target).toBeEnabled());
    await waitFor(() => expect(balance()).toHaveTextContent("100.00 PLAY"));
    hold = true;
    await userEvent.click(target);

    await waitFor(() => expect(balance()).toHaveTextContent("— PLAY"));
    expect(balance()).toHaveAttribute("aria-busy", "true");
  });
});
