import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import { AuthProvider } from "../../auth/AuthProvider";
import { setStoredSession } from "../../auth/sessionStore";
import { LobbyPage } from "./LobbyPage";
import type { GameCatalogItem } from "./useLobbyGames";

const CLASSIC_3REEL: GameCatalogItem = {
  gameId: "classic-3reel",
  name: "Classic 3-Reel",
  category: "CASINO_GAME",
  status: "AVAILABLE",
  description: "Classic 3-reel fruit slot with 5 fixed paylines. For-fun PLAY credits only.",
  launchPath: "/games/slots/classic-3reel",
};

const CASINO_GAMES: GameCatalogItem[] = [
  {
    gameId: "hi-low",
    name: "Hi-Lo Card Game",
    category: "CASINO_GAME",
    status: "COMING_SOON",
    description: "Guess whether the next card is higher or lower than the current card.",
  },
  CLASSIC_3REEL,
  {
    gameId: "roulette",
    name: "Roulette",
    category: "CASINO_GAME",
    status: "COMING_SOON",
    description: "Bet on where the ball lands on the spinning wheel.",
  },
  {
    gameId: "blackjack",
    name: "Blackjack",
    category: "CASINO_GAME",
    status: "COMING_SOON",
    description: "Beat the dealer by getting closest to twenty-one without going over.",
  },
];

const VIRTUAL_SPORTS: GameCatalogItem[] = [
  {
    gameId: "virtual-football",
    name: "Virtual Football",
    category: "VIRTUAL_SPORT",
    status: "COMING_SOON",
    description: "Watch simulated football matches and bet on the outcome.",
  },
  {
    gameId: "virtual-basketball",
    name: "Virtual Basketball",
    category: "VIRTUAL_SPORT",
    status: "COMING_SOON",
    description: "Watch simulated basketball games and bet on the outcome.",
  },
  {
    gameId: "virtual-tennis",
    name: "Virtual Tennis",
    category: "VIRTUAL_SPORT",
    status: "COMING_SOON",
    description: "Watch simulated tennis matches and bet on the outcome.",
  },
  {
    gameId: "virtual-baseball",
    name: "Virtual Baseball",
    category: "VIRTUAL_SPORT",
    status: "COMING_SOON",
    description: "Watch simulated baseball games and bet on the outcome.",
  },
];

const ALL_GAMES = [...CASINO_GAMES, ...VIRTUAL_SPORTS];

function jsonResponse(status: number, body: unknown) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function stubLobbyFetch(
  handler: (url: string) => Response | Promise<Response>,
  refresh: () => Response | Promise<Response> = () =>
    jsonResponse(401, { errorCode: "INVALID_REFRESH_TOKEN" }),
) {
  const calls: { url: string; init?: RequestInit }[] = [];
  const fn = vi.fn((input: string | URL | Request, init?: RequestInit) => {
    const url =
      typeof input === "string" ? input : input instanceof URL ? input.pathname : input.url;
    calls.push({ url, init });
    // LobbyPage reads the auth session for its CTA, so tests render inside
    // AuthProvider; its bootstrap refresh defaults to failing as a guest here
    // (a pre-set in-memory session survives a 401 bootstrap — see
    // AuthProvider). Catalog requests go to the per-test handler.
    if (url === "/v1/auth/refresh") {
      return Promise.resolve(refresh());
    }
    return Promise.resolve(handler(url));
  });
  vi.stubGlobal("fetch", fn);
  return calls;
}

function lobbyCalls(calls: { url: string; init?: RequestInit }[]) {
  return calls.filter((call) => call.url.startsWith("/v1/lobby/games"));
}

function renderLobby(state?: unknown) {
  return render(
    <MemoryRouter initialEntries={[{ pathname: "/", state }]}>
      <AuthProvider>
        <LobbyPage />
      </AuthProvider>
    </MemoryRouter>,
  );
}

function renderLobbyWithSlotRoute() {
  return render(
    <MemoryRouter initialEntries={["/"]}>
      <AuthProvider>
        <Routes>
          <Route path="/" element={<LobbyPage />} />
          <Route path="/games/slots/classic-3reel" element={<h1>Classic 3-Reel destination</h1>} />
        </Routes>
      </AuthProvider>
    </MemoryRouter>,
  );
}

describe("LobbyPage", () => {
  afterEach(() => {
    cleanup();
    setStoredSession(null);
    vi.unstubAllGlobals();
  });

  it("renders the public catalog for a guest with Available and Coming Soon cards and filter state", async () => {
    const calls = stubLobbyFetch(() => jsonResponse(200, { games: ALL_GAMES }));
    renderLobby();

    expect(
      await screen.findByRole("heading", { level: 1, name: "Casino Lobby" }),
    ).toBeInTheDocument();
    expect(screen.getAllByRole("heading", { level: 1 })).toHaveLength(1);
    expect(screen.getByRole("note")).toHaveTextContent(/no real money/i);

    for (const game of ALL_GAMES) {
      expect(screen.getByRole("heading", { level: 2, name: game.name })).toBeInTheDocument();
      expect(screen.getByText(game.description)).toBeInTheDocument();
    }
    expect(screen.getAllByText("Casino Game")).toHaveLength(4);
    expect(screen.getAllByText("Virtual Sport")).toHaveLength(4);

    const comingSoonButtons = screen.getAllByRole("button", { name: "Coming Soon" });
    expect(comingSoonButtons).toHaveLength(7);
    for (const button of comingSoonButtons) expect(button).toBeDisabled();
    expect(screen.getAllByText("This game is not available yet.")).toHaveLength(7);
    expect(screen.getByRole("button", { name: "Play Classic 3-Reel" })).not.toBeDisabled();
    expect(screen.getByText("Available")).toBeInTheDocument();

    expect(screen.getByRole("button", { name: "All" })).toHaveAttribute("aria-pressed", "true");
    expect(screen.getByRole("button", { name: "Casino Games" })).toHaveAttribute(
      "aria-pressed",
      "false",
    );
    expect(screen.getByRole("button", { name: "Virtual Sports" })).toHaveAttribute(
      "aria-pressed",
      "false",
    );
    expect(screen.getByText("8 games")).toBeInTheDocument();

    const catalogCalls = lobbyCalls(calls);
    expect(catalogCalls).toHaveLength(1);
    expect(catalogCalls[0].url).toBe("/v1/lobby/games");
    const headers = catalogCalls[0].init?.headers as Record<string, string>;
    expect(headers.Authorization).toBeUndefined();
  });

  it("never sends the session token or refreshes for the public catalog, even when authenticated", async () => {
    setStoredSession({
      accessToken: "jwt-test-session",
      expiresAt: Date.now() + 900_000,
      lastLoginAt: null,
    });
    const calls = stubLobbyFetch(() => jsonResponse(200, { games: ALL_GAMES }));
    renderLobby();

    expect(
      await screen.findByRole("heading", { level: 2, name: "Hi-Lo Card Game" }),
    ).toBeInTheDocument();
    const catalogCalls = lobbyCalls(calls);
    expect(catalogCalls.map((call) => call.url)).toEqual(["/v1/lobby/games"]);
    const headers = catalogCalls[0].init?.headers as Record<string, string>;
    expect(headers.Authorization).toBeUndefined();
    // Authenticated COMING_SOON treatment is unchanged: disabled CTA.
    const comingSoonButtons = screen.getAllByRole("button", { name: "Coming Soon" });
    expect(comingSoonButtons).toHaveLength(7);
    for (const button of comingSoonButtons) expect(button).toBeDisabled();
    expect(screen.getByRole("button", { name: "Play Classic 3-Reel" })).not.toBeDisabled();
    expect(window.localStorage.length).toBe(0);
    expect(window.sessionStorage.length).toBe(0);
  });

  it("filters by category via the API and tracks the pressed filter and result count", async () => {
    const calls = stubLobbyFetch((url) => {
      if (url.includes("category=VIRTUAL_SPORT"))
        return jsonResponse(200, { games: VIRTUAL_SPORTS });
      if (url.includes("category=CASINO_GAME")) return jsonResponse(200, { games: CASINO_GAMES });
      return jsonResponse(200, { games: ALL_GAMES });
    });
    renderLobby();
    expect(
      await screen.findByRole("heading", { level: 2, name: "Hi-Lo Card Game" }),
    ).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Virtual Sports" }));
    expect(
      await screen.findByRole("heading", { level: 2, name: "Virtual Football" }),
    ).toBeInTheDocument();
    expect(
      screen.queryByRole("heading", { level: 2, name: "Hi-Lo Card Game" }),
    ).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Virtual Sports" })).toHaveAttribute(
      "aria-pressed",
      "true",
    );
    expect(screen.getByRole("button", { name: "All" })).toHaveAttribute("aria-pressed", "false");
    expect(screen.getByText("4 games")).toBeInTheDocument();
    expect(lobbyCalls(calls).at(-1)?.url).toContain("category=VIRTUAL_SPORT");

    fireEvent.click(screen.getByRole("button", { name: "Casino Games" }));
    expect(await screen.findByRole("heading", { level: 2, name: "Roulette" })).toBeInTheDocument();
    expect(
      screen.queryByRole("heading", { level: 2, name: "Virtual Football" }),
    ).not.toBeInTheDocument();
    expect(lobbyCalls(calls).at(-1)?.url).toContain("category=CASINO_GAME");

    fireEvent.click(screen.getByRole("button", { name: "All" }));
    expect(
      await screen.findByRole("heading", { level: 2, name: "Virtual Tennis" }),
    ).toBeInTheDocument();
    expect(lobbyCalls(calls).at(-1)?.url).toBe("/v1/lobby/games");
  });

  it("shows an accessible loading region while the catalog is in flight", async () => {
    let resolveFetch: (response: Response) => void = () => {};
    const pending = new Promise<Response>((resolve) => {
      resolveFetch = resolve;
    });
    stubLobbyFetch(() => pending);
    renderLobby();

    const region = screen.getByRole("region", { name: "Loading games" });
    expect(region).toHaveAttribute("aria-busy", "true");
    expect(screen.getByText("Loading games…")).toBeInTheDocument();
    expect(screen.queryByRole("heading", { level: 2 })).not.toBeInTheDocument();

    resolveFetch(jsonResponse(200, { games: CASINO_GAMES }));
    expect(await screen.findByRole("heading", { level: 2, name: "Blackjack" })).toBeInTheDocument();
    expect(screen.queryByRole("region", { name: "Loading games" })).not.toBeInTheDocument();
  });

  it("shows a user-safe ProblemDetail error with Retry disabled while refetching, then recovers", async () => {
    let resolveRetry: (response: Response) => void = () => {};
    const retryPending = new Promise<Response>((resolve) => {
      resolveRetry = resolve;
    });
    let requestCount = 0;
    stubLobbyFetch(() => {
      requestCount += 1;
      if (requestCount === 1) {
        return jsonResponse(503, {
          type: "about:blank",
          title: "Service Unavailable",
          status: 503,
          detail: "database exploded at LobbyService.java:42",
          errorCode: "SERVICE_UNAVAILABLE",
        });
      }
      return retryPending;
    });
    renderLobby();

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent(/load the game catalog right now/i);
    expect(alert).not.toHaveTextContent(/SERVICE_UNAVAILABLE|LobbyService|database exploded/i);
    expect(screen.queryByRole("heading", { level: 2 })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Retry" }));
    expect(screen.getByRole("button", { name: "Retry" })).toBeDisabled();

    resolveRetry(jsonResponse(200, { games: ALL_GAMES }));
    expect(
      await screen.findByRole("heading", { level: 2, name: "Virtual Baseball" }),
    ).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("treats a 401 from the public catalog as a load error and does not refresh for the catalog", async () => {
    const calls = stubLobbyFetch(() =>
      jsonResponse(401, { title: "Unauthorized", status: 401, errorCode: "UNAUTHORIZED" }),
    );
    renderLobby();

    expect(await screen.findByRole("alert")).toHaveTextContent(/load the game catalog/i);
    expect(lobbyCalls(calls).map((call) => call.url)).toEqual(["/v1/lobby/games"]);
    // The only refresh is AuthProvider's one-time bootstrap; the catalog
    // request itself is sent with auth: false and never triggers a refresh.
    expect(calls.filter((call) => call.url === "/v1/auth/refresh")).toHaveLength(1);
  });

  it("treats a malformed success body as a load error instead of crashing", async () => {
    stubLobbyFetch(() => jsonResponse(200, { accessToken: "not-a-catalog" }));
    renderLobby();

    expect(await screen.findByRole("alert")).toHaveTextContent(/load the game catalog/i);
    expect(screen.queryByRole("heading", { level: 2 })).not.toBeInTheDocument();
  });

  it("shows the empty state for a filter with no games and recovers via Show All Games", async () => {
    stubLobbyFetch((url) => {
      if (url.includes("category=VIRTUAL_SPORT")) return jsonResponse(200, { games: [] });
      return jsonResponse(200, { games: ALL_GAMES });
    });
    renderLobby();
    expect(
      await screen.findByRole("heading", { level: 2, name: "Hi-Lo Card Game" }),
    ).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Virtual Sports" }));
    expect(
      await screen.findByRole("heading", {
        level: 2,
        name: "No games match this category right now.",
      }),
    ).toBeInTheDocument();
    expect(screen.getByText("0 games")).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Show All Games" }));
    expect(
      await screen.findByRole("heading", { level: 2, name: "Virtual Football" }),
    ).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "All" })).toHaveAttribute("aria-pressed", "true");
  });

  it("renders an Available badge and enabled Play button for an AVAILABLE game for an active player", async () => {
    setStoredSession({
      accessToken: "jwt-test-session",
      expiresAt: Date.now() + 900_000,
      lastLoginAt: null,
    });
    stubLobbyFetch(() =>
      jsonResponse(200, {
        games: [CLASSIC_3REEL],
      }),
    );
    renderLobby();

    expect(await screen.findByText("Available")).toBeInTheDocument();
    const play = screen.getByRole("button", { name: "Play Classic 3-Reel" });
    expect(play).not.toBeDisabled();
    expect(screen.getByText("1 game")).toBeInTheDocument();
    // ACTIVE Play never opens the guest auth modal.
    fireEvent.click(play);
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  });

  it("guest Play on an AVAILABLE game opens the auth modal and Escape restores focus to Play", async () => {
    stubLobbyFetch(() =>
      jsonResponse(200, {
        games: [CLASSIC_3REEL],
      }),
    );
    renderLobby();

    expect(await screen.findByText("Available")).toBeInTheDocument();
    const play = screen.getByRole("button", { name: "Play Classic 3-Reel" });
    expect(play).not.toBeDisabled();

    play.focus();
    fireEvent.click(play);

    expect(
      screen.getByRole("heading", { level: 2, name: "Sign in to play Classic 3-Reel" }),
    ).toBeInTheDocument();
    expect(screen.getByRole("dialog")).toHaveAttribute("aria-modal", "true");
    expect(screen.getByText(/ACTIVE 18\+/)).toBeInTheDocument();
    const login = screen.getByRole("link", { name: "Log In" });
    expect(login).toHaveAttribute("href", "/login?returnTo=%2Fgames%2Fslots%2Fclassic-3reel");
    expect(screen.getByRole("link", { name: "Create Account" })).toHaveAttribute(
      "href",
      "/register",
    );
    // Initial focus lands on the primary safe control (Log In, ui-spec §7).
    expect(login).toHaveFocus();

    fireEvent.keyDown(document, { key: "Escape" });

    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(play).toHaveFocus();
  });

  it("guest Continue Browsing closes the auth modal and restores focus to Play", async () => {
    stubLobbyFetch(() =>
      jsonResponse(200, {
        games: [CLASSIC_3REEL],
      }),
    );
    renderLobby();

    const play = await screen.findByRole("button", { name: "Play Classic 3-Reel" });
    play.focus();
    fireEvent.click(play);
    expect(screen.getByRole("dialog")).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Continue Browsing" }));

    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(play).toHaveFocus();
  });

  it("CR-1: re-clicking the selected category after a failed load refetches and recovers", async () => {
    let requestCount = 0;
    const calls = stubLobbyFetch(() => {
      requestCount += 1;
      if (requestCount === 1) {
        return jsonResponse(503, {
          title: "Service Unavailable",
          status: 503,
          errorCode: "SERVICE_UNAVAILABLE",
        });
      }
      return jsonResponse(200, { games: ALL_GAMES });
    });
    renderLobby();

    expect(await screen.findByRole("alert")).toHaveTextContent(/load the game catalog/i);
    expect(screen.getByRole("button", { name: "All" })).toHaveAttribute("aria-pressed", "true");

    // Regression: same-category click used to set loading with no effect
    // re-run, wedging on the skeleton forever instead of refetching.
    fireEvent.click(screen.getByRole("button", { name: "All" }));

    expect(
      await screen.findByRole("heading", { level: 2, name: "Hi-Lo Card Game" }),
    ).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    expect(screen.queryByRole("region", { name: "Loading games" })).not.toBeInTheDocument();
    expect(lobbyCalls(calls).map((call) => call.url)).toEqual([
      "/v1/lobby/games",
      "/v1/lobby/games",
    ]);
  });

  it("CR-1: re-clicking the active category after success refetches and does not stay busy", async () => {
    const calls = stubLobbyFetch(() => jsonResponse(200, { games: ALL_GAMES }));
    renderLobby();

    expect(
      await screen.findByRole("heading", { level: 2, name: "Hi-Lo Card Game" }),
    ).toBeInTheDocument();
    const gamesRegion = screen.getByRole("region", { name: "Games" });
    expect(gamesRegion).not.toHaveAttribute("aria-busy", "true");

    fireEvent.click(screen.getByRole("button", { name: "All" }));

    await waitFor(() => expect(lobbyCalls(calls)).toHaveLength(2));
    await waitFor(() =>
      expect(screen.getByRole("region", { name: "Games" })).not.toHaveAttribute(
        "aria-busy",
        "true",
      ),
    );
    expect(screen.getByRole("heading", { level: 2, name: "Virtual Baseball" })).toBeInTheDocument();
  });

  it("keeps the signed-out confirmation banner after explicit logout", async () => {
    stubLobbyFetch(() => jsonResponse(200, { games: ALL_GAMES }));
    renderLobby({ signedOut: true });

    expect(await screen.findByText("You have been signed out.")).toBeInTheDocument();
    expect(
      await screen.findByRole("heading", { level: 2, name: "Hi-Lo Card Game" }),
    ).toBeInTheDocument();
  });

  it("guest-vs-ACTIVE Play on classic-3reel: guest opens auth modal with returnTo, ACTIVE navigates to the slot route", async () => {
    stubLobbyFetch(() => jsonResponse(200, { games: [CLASSIC_3REEL] }));
    renderLobbyWithSlotRoute();

    const guestPlay = await screen.findByRole("button", { name: "Play Classic 3-Reel" });
    fireEvent.click(guestPlay);
    expect(screen.getByRole("dialog")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Log In" })).toHaveAttribute(
      "href",
      "/login?returnTo=%2Fgames%2Fslots%2Fclassic-3reel",
    );
    expect(
      screen.queryByRole("heading", { level: 1, name: "Classic 3-Reel destination" }),
    ).not.toBeInTheDocument();
    cleanup();

    setStoredSession({
      accessToken: "jwt-test-session",
      expiresAt: Date.now() + 900_000,
      lastLoginAt: null,
    });
    stubLobbyFetch(() => jsonResponse(200, { games: [CLASSIC_3REEL] }));
    renderLobbyWithSlotRoute();

    const activePlay = await screen.findByRole("button", { name: "Play Classic 3-Reel" });
    fireEvent.click(activePlay);
    expect(
      await screen.findByRole("heading", { level: 1, name: "Classic 3-Reel destination" }),
    ).toBeInTheDocument();
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  });

  const CLASSIC_3REEL_WITHOUT_LAUNCH_PATH: GameCatalogItem = {
    gameId: "classic-3reel",
    name: "Classic 3-Reel",
    category: "CASINO_GAME",
    status: "AVAILABLE",
    description: CLASSIC_3REEL.description,
  };

  it.each<[string, GameCatalogItem]>([
    ["missing", CLASSIC_3REEL_WITHOUT_LAUNCH_PATH],
    ["null", { ...CLASSIC_3REEL, launchPath: null }],
    ["non-slot /wallet", { ...CLASSIC_3REEL, launchPath: "/wallet" }],
    ["non-exact /football/", { ...CLASSIC_3REEL, launchPath: "/football/" }],
    ["alias route", { ...CLASSIC_3REEL, launchPath: "/virtual-sports/football" }],
    ["protocol-relative //host", { ...CLASSIC_3REEL, launchPath: "//host" }],
    [
      "absolute URL",
      { ...CLASSIC_3REEL, launchPath: "https://evil.example/games/slots/classic-3reel" },
    ],
    ["encoded separator", { ...CLASSIC_3REEL, launchPath: "/games/slots/%2fclassic-3reel" }],
    ["control character", { ...CLASSIC_3REEL, launchPath: "/games/slots/classic\u0000-3reel" }],
  ])("treats a %s launchPath as unavailable for guest and ACTIVE players", async (_label, game) => {
    stubLobbyFetch(() => jsonResponse(200, { games: [game] }));
    renderLobbyWithSlotRoute();

    const comingSoon = await screen.findByRole("button", { name: "Coming Soon" });
    expect(comingSoon).toBeDisabled();
    expect(screen.getByText("This game is not available yet.")).toBeInTheDocument();
    expect(screen.queryByText("Available")).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Play Classic 3-Reel" })).not.toBeInTheDocument();
    cleanup();

    setStoredSession({
      accessToken: "jwt-test-session",
      expiresAt: Date.now() + 900_000,
      lastLoginAt: null,
    });
    stubLobbyFetch(() => jsonResponse(200, { games: [game] }));
    renderLobbyWithSlotRoute();

    expect(await screen.findByRole("button", { name: "Coming Soon" })).toBeDisabled();
    expect(screen.queryByRole("button", { name: "Play Classic 3-Reel" })).not.toBeInTheDocument();
    expect(
      screen.queryByRole("heading", { level: 1, name: "Classic 3-Reel destination" }),
    ).not.toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 1, name: "Casino Lobby" })).toBeInTheDocument();
  });

  it("gates AVAILABLE Play while the bootstrap session refresh is pending (#102)", async () => {
    let resolveRefresh: (response: Response) => void = () => undefined;
    const refreshPending = new Promise<Response>((resolve) => {
      resolveRefresh = resolve;
    });
    stubLobbyFetch(
      () =>
        jsonResponse(200, {
          games: [CLASSIC_3REEL],
        }),
      () => refreshPending,
    );
    renderLobby();

    expect(await screen.findByText("Available")).toBeInTheDocument();
    const play = screen.getByRole("button", { name: "Play Classic 3-Reel" });
    expect(play).toBeDisabled();
    fireEvent.click(play);
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();

    resolveRefresh(
      jsonResponse(200, {
        accessToken: "jwt-restored",
        tokenType: "Bearer",
        expiresInSeconds: 900,
        lastLoginAt: null,
      }),
    );

    await waitFor(() =>
      expect(screen.getByRole("button", { name: "Play Classic 3-Reel" })).toBeEnabled(),
    );
    const activePlay = screen.getByRole("button", { name: "Play Classic 3-Reel" });
    expect(activePlay).toBeEnabled();
    fireEvent.click(activePlay);
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  });

  it("keeps guest Play opening the auth modal once a deferred refresh resolves as guest", async () => {
    let resolveRefresh: (response: Response) => void = () => undefined;
    const refreshPending = new Promise<Response>((resolve) => {
      resolveRefresh = resolve;
    });
    stubLobbyFetch(
      () =>
        jsonResponse(200, {
          games: [CLASSIC_3REEL],
        }),
      () => refreshPending,
    );
    renderLobby();

    expect(await screen.findByText("Available")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Play Classic 3-Reel" })).toBeDisabled();

    resolveRefresh(jsonResponse(401, { errorCode: "INVALID_REFRESH_TOKEN" }));
    await waitFor(() =>
      expect(screen.getByRole("button", { name: "Play Classic 3-Reel" })).toBeEnabled(),
    );
    const play = screen.getByRole("button", { name: "Play Classic 3-Reel" });

    play.focus();
    fireEvent.click(play);
    expect(screen.getByRole("dialog")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Log In" })).toHaveAttribute(
      "href",
      "/login?returnTo=%2Fgames%2Fslots%2Fclassic-3reel",
    );

    fireEvent.keyDown(document, { key: "Escape" });
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(play).toHaveFocus();
  });
});
