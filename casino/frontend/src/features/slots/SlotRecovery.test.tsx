import { act, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { wipeSession } from "../../auth/sessionStore";
import { renderRouter } from "../../test/renderRouter";
import { slotConfig } from "../../test/slotTestData";

const PAGE = "/games/slots/classic-3reel";
const BASE = "/v1/slots/classic-3reel";
const ROUNDS = `${BASE}/rounds`;
const LATEST = `${ROUNDS}/latest`;
const BY_ID = `${ROUNDS}/r-1`;

type Reply = { status: number; body?: unknown } | Promise<{ status: number; body?: unknown }>;

const ok = (body: unknown) => ({ status: 200, body });
const none = { status: 204 };

/** `grid[reel][row]`; deliberately not symmetric, so a transposed table fails. */
const grid = [
  ["LEMON", "CHERRY", "CHERRY"],
  ["CHERRY", "CHERRY", "LEMON"],
  ["LEMON", "CHERRY", "LEMON"],
];
const shownRows = [
  ["Lemon", "Cherry", "Lemon"],
  ["Cherry WIN 1", "Cherry WIN 1", "Cherry WIN 1"],
  ["Cherry", "Lemon", "Lemon"],
];
const previewRows = Array<string[]>(3).fill(["Lemon", "Lemon", "Lemon"]);

const round = (status: "SETTLED" | "PAYOUT_PENDING") => ({
  roundId: "r-1",
  status,
  totalWin: 5,
  balanceAfterWager: 99,
  balanceAfterPayout: status === "SETTLED" ? 104 : null,
  currency: "PLAY",
  steps: [
    { type: "SPIN_LAND", grid },
    {
      type: "PAYLINE_WIN",
      paylineId: "line-1",
      symbolId: "CHERRY",
      matchCount: 3,
      lineWinMinorUnits: 500,
    },
    { type: "ROUND_COMPLETE", totalWinMinorUnits: 500 },
  ],
});
const inFlight = {
  ...round("SETTLED"),
  status: "INITIATED",
  totalWin: null,
  balanceAfterWager: null,
  balanceAfterPayout: null,
  steps: null,
};

/** Replies per `METHOD path`, in order; the last reply repeats. */
function serve(routes: Record<string, Reply[]>) {
  const replies: Record<string, Reply[]> = {
    "POST /v1/auth/refresh": [ok({ accessToken: "a", expiresInSeconds: 900 })],
    [`GET ${BASE}/config`]: [ok(slotConfig)],
    [`GET ${LATEST}`]: [none],
    "GET /v1/wallets/me": [ok({ balance: 100, currency: "PLAY" })],
    ...routes,
  };
  const fn = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>(async (url, init) => {
    const queue = replies[`${init?.method} ${url}`] ?? [{ status: 404, body: {} }];
    const reply = await (queue.length > 1 ? queue.shift()! : queue[0]!);
    return new Response(reply.status === 204 ? null : JSON.stringify(reply.body ?? {}), {
      status: reply.status,
    });
  });
  vi.stubGlobal("fetch", fn);
  return fn;
}

const calls = (fn: ReturnType<typeof serve>, method: string, path: string) =>
  fn.mock.calls.filter(([url, init]) => url === path && init?.method === method);

/** The visible symbols, top row first; a screen-reader row prefix is not part of the symbol. */
const rows = () =>
  [...document.querySelectorAll(".slot-grid tbody tr")].map((row) =>
    [...row.querySelectorAll("td")].map((cell) => cell.textContent!.replace(/^Row \d+: /, "")),
  );

const spinButton = () => screen.findByRole("button", { name: /^Spin, total bet/ });

async function clickSpin(user: ReturnType<typeof userEvent.setup>) {
  const target = await spinButton();
  await waitFor(() => expect(target).toBeEnabled());
  await user.click(target);
}

/** Spins with the reply held, leaves for the Lobby, and returns a way to answer the POST. */
async function leaveMidSpin(latest: Reply[], routes: Record<string, Reply[]> = {}) {
  let answer = () => {};
  const held = new Promise<{ status: number; body: unknown }>((resolve) => {
    answer = () => resolve(ok(round("SETTLED")));
  });
  const fetchFn = serve({ [`POST ${ROUNDS}`]: [held], [`GET ${LATEST}`]: latest, ...routes });
  const { router } = renderRouter(PAGE);
  const user = userEvent.setup();
  await clickSpin(user);
  await waitFor(() => expect(calls(fetchFn, "POST", ROUNDS)).toHaveLength(1));
  expect(rows()).toEqual(previewRows);

  await user.click(screen.getByRole("link", { name: "Back to Lobby" }));
  await waitFor(() => expect(router.state.location.pathname).toBe("/"));
  expect(screen.queryByRole("button", { name: /Spin/ })).not.toBeInTheDocument();

  return {
    fetchFn,
    answer: () => act(async () => answer()),
    comeBack: () => act(() => router.navigate(PAGE)),
  };
}

beforeEach(() => {
  vi.useFakeTimers({ shouldAdvanceTime: true });
  wipeSession(false);
});
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("leaving the slot route mid-spin and returning", () => {
  it("shows the latest round after a spin answered while away, with one POST", async () => {
    const game = await leaveMidSpin([none, ok(round("SETTLED"))]);
    await game.answer();
    await game.comeBack();

    expect(await screen.findByText("Total win: 5.00 PLAY")).toBeInTheDocument();
    expect(rows()).toEqual(shownRows);
    expect(await spinButton()).toBeEnabled();
    expect(calls(game.fetchFn, "GET", LATEST)).toHaveLength(2);
    expect(calls(game.fetchFn, "POST", ROUNDS)).toHaveLength(1);
  });

  it("locks Spin on a round still in flight, then shows it, with one POST", async () => {
    const game = await leaveMidSpin([none, ok(inFlight)], {
      [`GET ${BY_ID}`]: [ok(round("SETTLED"))],
    });
    await game.comeBack();

    expect(await screen.findByText("Completing previous spin…")).toBeInTheDocument();
    expect(await spinButton()).toBeDisabled();
    expect(rows()).toEqual(previewRows);

    await game.answer();
    await act(() => vi.advanceTimersByTimeAsync(1000));
    expect(await screen.findByText("Total win: 5.00 PLAY")).toBeInTheDocument();
    expect(rows()).toEqual(shownRows);
    expect(await spinButton()).toBeEnabled();
    expect(calls(game.fetchFn, "GET", BY_ID)).toHaveLength(1);
    expect(calls(game.fetchFn, "POST", ROUNDS)).toHaveLength(1);
  });
});

describe("slot grid symbols", () => {
  it("draws a settled spin reel by reel, as the server sent it", async () => {
    serve({ [`POST ${ROUNDS}`]: [ok(round("SETTLED"))] });
    renderRouter(PAGE);
    await clickSpin(userEvent.setup());

    await screen.findByText("Total win: 5.00 PLAY");
    expect(rows()).toEqual(shownRows);
  });

  it.each(["SETTLED", "PAYOUT_PENDING"] as const)(
    "draws a recovered %s round reel by reel, without a POST",
    async (status) => {
      const fetchFn = serve({ [`GET ${LATEST}`]: [ok(round(status))] });
      renderRouter(PAGE);

      await screen.findByText("Total win: 5.00 PLAY");
      expect(rows()).toEqual(shownRows);
      expect(calls(fetchFn, "POST", ROUNDS)).toHaveLength(0);
    },
  );
});
