import { act, cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { setStoredSession, wipeSession } from "../../auth/sessionStore";
import { renderRouter } from "../../test/renderRouter";

// The catalogue does not serve this entry yet; this is the shape the frontend accepts.
const FOOTBALL = {
  gameId: "virtual-football",
  name: "Virtual Football",
  category: "VIRTUAL_SPORT",
  status: "AVAILABLE",
  description: "Watch simulated football matches and bet on the outcome.",
  launchPath: "/football",
};

function stubFetch() {
  vi.stubGlobal("fetch", (input: string) => {
    const [status, body] =
      input === "/v1/auth/refresh"
        ? [401, { errorCode: "INVALID_REFRESH_TOKEN" }]
        : input.startsWith("/v1/lobby/games")
          ? [200, { games: [FOOTBALL] }]
          : [200, { items: [], page: 0, size: 20, totalItems: 0, totalPages: 0 }];
    return Promise.resolve(
      new Response(JSON.stringify(body), {
        status,
        headers: { "Content-Type": "application/json" },
      }),
    );
  });
}

function signIn() {
  setStoredSession({ accessToken: "jwt", expiresAt: Date.now() + 900_000, lastLoginAt: null });
}

const primaryNav = () => screen.getByRole("navigation", { name: "Primary" });
const footballHeading = () => screen.findByRole("heading", { level: 1, name: "Virtual Football" });

describe("football navigation and lobby launch", () => {
  afterEach(() => {
    cleanup();
    setStoredSession(null);
    vi.unstubAllGlobals();
  });

  it("asks a guest to sign in from the lobby card, returning to /football", async () => {
    stubFetch();
    renderRouter("/");

    const play = await screen.findByRole("button", { name: "Play Virtual Football" });
    await waitFor(() => expect(play).toBeEnabled());
    fireEvent.click(play);

    expect(
      within(screen.getByRole("dialog")).getByRole("link", { name: "Log In" }),
    ).toHaveAttribute("href", "/login?returnTo=%2Ffootball");
  });

  it("shows no Football header link to a guest", async () => {
    stubFetch();
    renderRouter("/");

    await within(primaryNav()).findByRole("link", { name: "Log In" });
    expect(within(primaryNav()).queryByRole("link", { name: "Football" })).not.toBeInTheDocument();
  });

  it("takes a player from the lobby card to /football", async () => {
    signIn();
    stubFetch();
    const { router } = renderRouter("/");

    const play = await screen.findByRole("button", { name: "Play Virtual Football" });
    await waitFor(() => expect(play).toBeEnabled());
    fireEvent.click(play);

    expect(await footballHeading()).toBeInTheDocument();
    expect(router.state.location.pathname).toBe("/football");
  });

  it("takes a player from the header link to /football and marks it current", async () => {
    signIn();
    stubFetch();
    const { router } = renderRouter("/");

    fireEvent.click(await within(primaryNav()).findByRole("link", { name: "Football" }));

    expect(await footballHeading()).toBeInTheDocument();
    expect(router.state.location.pathname).toBe("/football");
    expect(within(primaryNav()).getByRole("link", { name: "Football" })).toHaveAttribute(
      "aria-current",
      "page",
    );
  });

  it.each(["/self-exclusion", "/responsible-gambling", "/Responsible-Gambling/"])(
    "shows a signed-in player no Football header link on %s",
    async (path) => {
      signIn();
      stubFetch();
      renderRouter(path);

      // The other account links stay, so the player is still signed in.
      await within(primaryNav()).findByRole("link", { name: "Wallet" });
      expect(
        within(primaryNav()).queryByRole("link", { name: "Football" }),
      ).not.toBeInTheDocument();
    },
  );

  it("removes the Football header link when an exclusion wipes the session", async () => {
    signIn();
    stubFetch();
    const { router } = renderRouter("/");
    await within(primaryNav()).findByRole("link", { name: "Football" });

    act(() => wipeSession(true));

    expect(within(primaryNav()).getByRole("link", { name: "Log In" })).toBeInTheDocument();
    expect(within(primaryNav()).queryByRole("link", { name: "Football" })).not.toBeInTheDocument();
    // Still on the lobby, so the session wipe removed the link, not the route rule.
    expect(router.state.location.pathname).toBe("/");
  });
});
