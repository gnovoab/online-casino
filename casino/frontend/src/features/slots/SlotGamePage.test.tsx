import { readFileSync } from "node:fs";
import { join } from "node:path";
import { act, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { getExcluded, getStoredSession, wipeSession } from "../../auth/sessionStore";
import { FakeBroadcastChannel, stubBroadcastChannel } from "../../test/fakeBroadcastChannel";
import { renderRouter } from "../../test/renderRouter";
import { slotConfig } from "../../test/slotTestData";

const ROUTE = "/games/slots/classic-3reel";
const CONFIG = "/v1/slots/classic-3reel/config";
const WALLET = "/v1/wallets/me";
const LATEST = "/v1/slots/classic-3reel/rounds/latest";

type Reply = { status: number; body?: unknown; headers?: Record<string, string> };

const config: Reply = { status: 200, body: slotConfig };
const wallet: Reply = { status: 200, body: { balance: 100, currency: "PLAY" } };
const token = (accessToken: string): Reply => ({
  status: 200,
  body: { accessToken, expiresInSeconds: 900 },
});
const problem = (status: number, errorCode: string, headers?: Record<string, string>): Reply => ({
  status,
  body: { errorCode },
  headers,
});

/** Replies per path, in order; the last reply of a path repeats. */
function serve(routes: Record<string, (Reply | "offline")[]>) {
  const replies: typeof routes = {
    "/v1/auth/refresh": [token("access-1")],
    [CONFIG]: [config],
    [LATEST]: [{ status: 204 }],
    [WALLET]: [wallet],
    "/v1/lobby/games": [{ status: 200, body: { games: [] } }],
    ...routes,
  };
  const fn = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>((url) => {
    const queue = replies[url] ?? [problem(404, "UNKNOWN")];
    const reply = queue.length > 1 ? queue.shift()! : queue[0]!;
    if (reply === "offline") return Promise.reject(new TypeError("offline"));
    return Promise.resolve(
      new Response(reply.status === 204 ? null : JSON.stringify(reply.body ?? {}), {
        status: reply.status,
        headers: { "Content-Type": "application/json", ...reply.headers },
      }),
    );
  });
  vi.stubGlobal("fetch", fn);
  return fn;
}

const paths = (fn: ReturnType<typeof serve>) => fn.mock.calls.map(([url]) => url);
const heading = (name: string) => screen.findByRole("heading", { level: 1, name });
/** Focus moves in an effect, which may run after the heading is first found. */
const expectFocus = (element: HTMLElement) => waitFor(() => expect(element).toHaveFocus());
const guest = [problem(401, "INVALID_REFRESH_TOKEN")];

beforeEach(() => wipeSession(false));
afterEach(() => {
  FakeBroadcastChannel.reset();
  vi.unstubAllGlobals();
});

describe("slot game route", () => {
  it("spaces Back to Lobby away from the control above it", () => {
    const slotsCss = readFileSync(join(process.cwd(), "src/features/slots/slots.css"), "utf8");
    expect(slotsCss).toMatch(/\.slot-back-link\s*\{[^}]*margin-top:\s*var\(--casino-spacing-4\);/);
  });

  it("sends a guest to login with the return path, then back after sign-in (AC-UI-2)", async () => {
    const fetchFn = serve({
      "/v1/auth/refresh": guest,
      "/v1/auth/login": [token("access-login")],
    });
    const { router } = renderRouter(ROUTE);

    await heading("Sign In");
    expect(router.state.location.search).toBe(`?returnTo=${encodeURIComponent(ROUTE)}`);
    expect(paths(fetchFn)).not.toContain(CONFIG);
    expect(paths(fetchFn)).not.toContain(WALLET);

    const user = userEvent.setup();
    await user.type(screen.getByLabelText(/email or username/i), "player");
    await user.type(screen.getByLabelText(/^password/i), "Sup3r-secret-pass!");
    await user.click(screen.getByRole("button", { name: /sign in|log in/i }));

    await heading("Classic 3-Reel");
    expect(router.state.location.pathname).toBe(ROUTE);
  });

  it("loads config and balance for an active player, with no spin and no storage", async () => {
    const fetchFn = serve({});
    const { container } = renderRouter(ROUTE);

    await heading("Classic 3-Reel");
    expect(await screen.findByText("100.00 PLAY", { selector: "dd" })).toBeInTheDocument();
    expect(screen.getByText(/No Real Money/)).toBeInTheDocument();
    const back = screen.getByRole("link", { name: "Back to Lobby" });
    expect(back).toHaveAttribute("href", "/");
    expect(back).toHaveClass("btn", "btn-secondary");
    expect(back.closest("p")).toHaveClass("slot-back-link");
    const configCall = fetchFn.mock.calls.find(([url]) => url === CONFIG);
    expect(configCall?.[1]?.headers).toMatchObject({
      Authorization: "Bearer access-1",
      "X-Casino-Client": "web",
    });
    expect(fetchFn.mock.calls.filter(([, init]) => init?.method === "POST")).toHaveLength(1);
    expect(container.querySelector("canvas")).toBeNull();
    expect(localStorage).toHaveLength(0);
    expect(sessionStorage).toHaveLength(0);
  });

  it("announces the loading state while the config is pending", async () => {
    serve({});
    const fetchFn = globalThis.fetch;
    vi.stubGlobal("fetch", (url: string, init?: RequestInit) =>
      url === CONFIG ? new Promise<Response>(() => {}) : fetchFn(url, init),
    );
    renderRouter(ROUTE);

    expect(
      await screen.findByText("Loading Classic 3-Reel…", { selector: ".sr-only" }),
    ).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Back to Lobby" })).toBeInTheDocument();
  });

  it("aborts the in-flight config and balance reads on leaving the route", async () => {
    serve({});
    const served = globalThis.fetch;
    const signals: AbortSignal[] = [];
    vi.stubGlobal("fetch", (url: string, init?: RequestInit) => {
      // The shell header also reads the wallet, without a signal.
      if ((url === CONFIG || url === WALLET) && init?.signal) {
        signals.push(init.signal);
        return new Promise<Response>(() => {});
      }
      return served(url, init);
    });
    const { router } = renderRouter(ROUTE);
    await waitFor(() => expect(signals).toHaveLength(2));
    expect(signals.map((signal) => signal.aborted)).toEqual([false, false]);

    await userEvent.click(screen.getByRole("link", { name: "Back to Lobby" }));

    await waitFor(() => expect(router.state.location.pathname).toBe("/"));
    expect(signals.map((signal) => signal.aborted)).toEqual([true, true]);
  });

  it("renders Game Not Found with focus and a way back, without server detail (AC-UI-3)", async () => {
    serve({
      "/v1/slots/unknown-slot/config": [
        { status: 404, body: { errorCode: "GAME_NOT_FOUND", detail: "stack at Foo.java" } },
      ],
    });
    const { router } = renderRouter("/games/slots/unknown-slot");

    await expectFocus(await heading("Game Not Found"));
    expect(screen.getByRole("alert")).toHaveTextContent("Game not found.");
    expect(screen.queryByText(/Foo\.java/)).not.toBeInTheDocument();

    await userEvent.click(screen.getByRole("link", { name: "Back to Lobby" }));
    await waitFor(() => expect(router.state.location.pathname).toBe("/"));
  });

  it.each<[string, Reply | "offline"]>([
    ["slot-engine is unreachable", "offline"],
    ["the service returns 503", problem(503, "SERVICE_UNAVAILABLE")],
    ["a 404 is not GAME_NOT_FOUND", problem(404, "UNKNOWN")],
    ["the body is not a game config", { status: 200, body: {} }],
  ])("shows a retryable load error when %s", async (_name, failure) => {
    serve({ [CONFIG]: [failure, config] });
    renderRouter(ROUTE);

    await expectFocus(await heading("Couldn’t load this game"));
    expect(screen.getByRole("alert")).toHaveTextContent("We couldn’t load Classic 3-Reel");
    await userEvent.click(screen.getByRole("button", { name: "Retry" }));
    await expectFocus(await heading("Classic 3-Reel"));
  });

  it("holds Retry until Retry-After has elapsed on 429", async () => {
    serve({
      [CONFIG]: [problem(429, "RATE_LIMIT_EXCEEDED", { "Retry-After": "1" }), config],
    });
    renderRouter(ROUTE);

    await heading("Couldn’t load this game");
    expect(screen.getByRole("alert")).toHaveTextContent("Please wait 1 second before");
    expect(screen.getByRole("button", { name: "Retry" })).toBeDisabled();
    await waitFor(() => expect(screen.getByRole("button", { name: "Retry" })).toBeEnabled(), {
      timeout: 3000,
    });
  });

  it("announces the wait once while the visible countdown ticks", async () => {
    serve({ [CONFIG]: [problem(429, "RATE_LIMIT_EXCEEDED", { "Retry-After": "2" })] });
    renderRouter(ROUTE);

    await heading("Couldn’t load this game");
    const alert = screen.getByRole("alert");
    expect(alert).toHaveTextContent("Please wait 2 seconds");
    const ticked = await screen.findByText(/Please wait 1 second before/, {}, { timeout: 3000 });
    expect(ticked.closest("[role], [aria-live]")).toBeNull();
    expect(screen.getByRole("alert")).toBe(alert);
    expect(alert).toHaveTextContent("Please wait 2 seconds");
  });

  it.each<[string, Reply]>([
    ["503", problem(503, "SERVICE_UNAVAILABLE")],
    ["a malformed body", { status: 200, body: { balance: "100", currency: "PLAY" } }],
  ])("keeps the game page and offers Retry when the balance fails with %s", async (_n, bad) => {
    // The shell header and the page each read the wallet on mount, then again after the
    // previous-spin check, so four reads fail before the player's Retry.
    const fetchFn = serve({ [WALLET]: [bad, bad, bad, bad, wallet] });
    renderRouter(ROUTE);

    await heading("Classic 3-Reel");
    expect(await screen.findByText("Balance couldn’t be loaded right now.")).toBeInTheDocument();
    await waitFor(() => expect(paths(fetchFn).filter((url) => url === WALLET)).toHaveLength(4));
    expect(await screen.findByText("— PLAY")).toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole("button", { name: "Retry" })).toBeEnabled());
    await userEvent.click(screen.getByRole("button", { name: "Retry" }));
    expect(await screen.findByText("100.00 PLAY", { selector: "dd" })).toBeInTheDocument();
    await expectFocus(screen.getByRole("heading", { level: 1, name: "Classic 3-Reel" }));
  });

  it("shows the rate-limit wait for a throttled balance", async () => {
    const throttled = problem(429, "RATE_LIMIT_EXCEEDED", { "Retry-After": "30" });
    serve({ [WALLET]: [throttled] });
    renderRouter(ROUTE);

    expect(await screen.findByRole("alert")).toHaveTextContent("Please wait 30 seconds");
    expect(screen.getByRole("button", { name: "Retry" })).toBeDisabled();
  });

  it("refreshes an expired token through the shared coordinator and replays (AC-UI-4)", async () => {
    const fetchFn = serve({
      "/v1/auth/refresh": [token("access-1"), token("access-2")],
      [CONFIG]: [problem(401, "UNAUTHORIZED"), config],
    });
    renderRouter(ROUTE);

    await heading("Classic 3-Reel");
    const configCalls = fetchFn.mock.calls.filter(([url]) => url === CONFIG);
    expect(configCalls.at(-1)?.[1]?.headers).toMatchObject({ Authorization: "Bearer access-2" });
    expect(localStorage).toHaveLength(0);
    expect(sessionStorage).toHaveLength(0);
  });

  it("returns to login with the return path when the session cannot be refreshed", async () => {
    serve({
      "/v1/auth/refresh": [token("access-1"), ...guest],
      [CONFIG]: [problem(401, "UNAUTHORIZED")],
    });
    const { router } = renderRouter(ROUTE);

    await heading("Sign In");
    expect(router.state.location.search).toBe(`?returnTo=${encodeURIComponent(ROUTE)}`);
  });

  it("leaves the route for the responsible gambling page on 403 SELF_EXCLUDED", async () => {
    serve({ [CONFIG]: [problem(403, "SELF_EXCLUDED")] });
    const { router } = renderRouter(ROUTE);

    await waitFor(() => expect(router.state.location.pathname).toBe("/responsible-gambling"));
  });

  it.each([
    ["an encoded slash", "classic%2F3reel"],
    ["an encoded traversal", "..%2F..%2Fwallets%2Fme"],
    ["a dot segment", "%2E"],
    ["a double dot segment", "%2E%2E"],
    ["65 characters", "a".repeat(65)],
  ])("renders Game Not Found without a request for %s", async (_name, gameId) => {
    const fetchFn = serve({});
    renderRouter(`/games/slots/${gameId}`);

    await expectFocus(await heading("Game Not Found"));
    expect(paths(fetchFn).filter((url) => url.includes("/slots"))).toEqual([]);
    // Only the shell header reads the wallet.
    expect(paths(fetchFn).filter((url) => url === WALLET)).toHaveLength(1);
  });

  it("clears the session and leaves on 403 SELF_EXCLUDED from the wallet", async () => {
    serve({ [WALLET]: [problem(403, "SELF_EXCLUDED")] });
    const { router } = renderRouter(ROUTE);

    await waitFor(() => expect(router.state.location.pathname).toBe("/responsible-gambling"));
    expect(getStoredSession()).toBeNull();
    expect(getExcluded()).toBe(true);
  });

  it.each([
    ["logged-out", "/login", false],
    ["self-excluded", "/responsible-gambling", true],
  ])("clears the session when a sibling tab broadcasts %s", async (type, path, excluded) => {
    stubBroadcastChannel();
    serve({});
    const { router } = renderRouter(ROUTE);
    await heading("Classic 3-Reel");
    expect(getStoredSession()).not.toBeNull();

    act(() => new FakeBroadcastChannel("casino-auth").postMessage({ type }));

    await waitFor(() => expect(router.state.location.pathname).toBe(path));
    expect(getStoredSession()).toBeNull();
    expect(getExcluded()).toBe(excluded);
  });
});
