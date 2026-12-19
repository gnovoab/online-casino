import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { createMemoryRouter, RouterProvider, type RouteObject } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiError, apiRequest } from "../api/client";
import { AuthProvider } from "../auth/AuthProvider";
import { getStoredSession, setStoredSession } from "../auth/sessionStore";
import { routes } from "../router";
import { FakeBroadcastChannel, stubBroadcastChannel } from "../test/fakeBroadcastChannel";
import { renderRouter } from "../test/renderRouter";

const refreshUnauthorized = () =>
  new Response(JSON.stringify({ errorCode: "INVALID_REFRESH_TOKEN" }), {
    status: 401,
    headers: { "Content-Type": "application/json" },
  });

const refreshOk = () =>
  new Response(
    JSON.stringify({
      accessToken: "jwt-session",
      tokenType: "Bearer",
      expiresInSeconds: 900,
      lastLoginAt: null,
    }),
    { status: 200, headers: { "Content-Type": "application/json" } },
  );

describe("route guards", () => {
  afterEach(() => {
    cleanup();
    setStoredSession(null);
    FakeBroadcastChannel.reset();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("renders public routes immediately while showing a header loading skeleton", async () => {
    let resolveRefresh: (response: Response) => void = () => {};
    const refreshResponse = new Promise<Response>((resolve) => {
      resolveRefresh = resolve;
    });
    vi.stubGlobal(
      "fetch",
      vi.fn(() => refreshResponse),
    );

    renderRouter("/");

    expect(screen.getByRole("heading", { level: 1, name: /casino lobby/i })).toBeInTheDocument();
    expect(screen.getAllByRole("status")).toHaveLength(1);
    expect(screen.getByRole("status")).toHaveAttribute("aria-busy", "true");
    expect(screen.getByRole("status")).toHaveTextContent("Loading session");
    expect(screen.queryByRole("link", { name: "Log In" })).not.toBeInTheDocument();

    resolveRefresh(refreshUnauthorized());
    await screen.findByRole("link", { name: "Log In" });
  });

  it("shows a skeleton instead of the login form until bootstrap resolves", async () => {
    let resolveRefresh: (response: Response) => void = () => {};
    const refreshResponse = new Promise<Response>((resolve) => {
      resolveRefresh = resolve;
    });
    vi.stubGlobal(
      "fetch",
      vi.fn(() => refreshResponse),
    );

    renderRouter("/login");

    expect(screen.getAllByRole("status")).toHaveLength(1);
    expect(screen.getByRole("status")).toHaveAttribute("aria-busy", "true");
    expect(screen.getByRole("status")).toHaveTextContent("Loading session");
    expect(screen.queryByRole("heading", { name: "Sign In" })).not.toBeInTheDocument();

    resolveRefresh(refreshUnauthorized());
    expect(await screen.findByRole("heading", { name: "Sign In" })).toBeInTheDocument();
  });

  it("shows a protected-page skeleton instead of flashing /login while bootstrap is pending", async () => {
    let resolveRefresh: (response: Response) => void = () => {};
    const refreshResponse = new Promise<Response>((resolve) => {
      resolveRefresh = resolve;
    });
    vi.stubGlobal(
      "fetch",
      vi.fn(() => refreshResponse),
    );

    const { router } = renderRouter("/profile");

    expect(screen.getAllByRole("status")).toHaveLength(1);
    expect(screen.getByRole("status")).toHaveAttribute("aria-busy", "true");
    expect(screen.getByRole("status")).toHaveTextContent("Loading session");
    expect(screen.queryByRole("heading", { name: "Sign In" })).not.toBeInTheDocument();

    resolveRefresh(refreshUnauthorized());
    expect(await screen.findByRole("heading", { name: "Sign In" })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe("/login");
    expect(router.state.location.search).toBe("?returnTo=%2Fprofile");
  });

  it.each([
    ["/wallet", "?returnTo=%2Fwallet"],
    ["/profile", "?returnTo=%2Fprofile"],
    ["/self-exclusion", "?returnTo=%2Fself-exclusion"],
    ["/wallet?tab=history", "?returnTo=%2Fwallet%3Ftab%3Dhistory"],
  ])("redirects unauthenticated %s to login with encoded returnTo", async (path, search) => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(refreshUnauthorized()));

    const { router } = renderRouter(path);

    await waitFor(() => expect(router.state.location.pathname).toBe("/login"));
    expect(router.state.location.search).toBe(search);
    expect(await screen.findByRole("heading", { name: "Sign In" })).toBeInTheDocument();
  });

  it.each([
    ["/wallet", "Play-Money Wallet"],
    ["/profile", "Player Profile"],
    ["/self-exclusion", "Self-Exclusion"],
  ])("lets an authenticated session into protected route %s", async (path, heading) => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(refreshOk()));

    renderRouter(path);

    expect(await screen.findByRole("heading", { level: 1, name: heading })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Log Out" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Wallet" })).toHaveAttribute("href", "/wallet");
    expect(screen.getByRole("link", { name: "Profile" })).toHaveAttribute("href", "/profile");
    if (path === "/wallet") {
      expect(screen.getByRole("link", { name: "Wallet" })).toHaveAttribute("aria-current", "page");
      expect(screen.getByRole("link", { name: "Profile" })).not.toHaveAttribute("aria-current");
    } else if (path === "/profile") {
      expect(screen.getByRole("link", { name: "Profile" })).toHaveAttribute("aria-current", "page");
      expect(screen.getByRole("link", { name: "Wallet" })).not.toHaveAttribute("aria-current");
    } else {
      expect(screen.getByRole("link", { name: "Wallet" })).not.toHaveAttribute("aria-current");
      expect(screen.getByRole("link", { name: "Profile" })).not.toHaveAttribute("aria-current");
    }
  });

  it("redirects an authenticated session from /login to a validated returnTo", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(refreshOk()));

    const { router } = renderRouter("/login?returnTo=%2Fwallet");

    await waitFor(() => expect(router.state.location.pathname).toBe("/wallet"));
    expect(await screen.findByRole("heading", { name: "Play-Money Wallet" })).toBeInTheDocument();
  });

  it("falls back to / when /login carries an unsafe returnTo", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(refreshOk()));

    const { router } = renderRouter("/login?returnTo=%2F%2Fevil.com");

    await waitFor(() => expect(router.state.location.pathname).toBe("/"));
    expect(await screen.findByRole("heading", { name: /casino lobby/i })).toBeInTheDocument();
  });

  it("redirects an authenticated session away from /register to /", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(refreshOk()));

    const { router } = renderRouter("/register");

    await waitFor(() => expect(router.state.location.pathname).toBe("/"));
    expect(await screen.findByRole("heading", { name: /casino lobby/i })).toBeInTheDocument();
  });

  it("renders the responsible gambling route for guests without promotional chrome", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(refreshUnauthorized()));

    renderRouter("/responsible-gambling");

    expect(
      await screen.findByRole("heading", { level: 1, name: "Responsible Gambling & Support" }),
    ).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "GAMSTOP" })).toHaveAttribute(
      "href",
      "https://www.gamstop.co.uk/",
    );
    expect(screen.getByRole("link", { name: "GAMSTOP" })).toHaveAttribute(
      "rel",
      "noopener noreferrer",
    );
    expect(screen.getByRole("link", { name: "BeGambleAware" })).toHaveAttribute(
      "href",
      "https://www.begambleaware.org/",
    );
    expect(screen.getByRole("link", { name: "BeGambleAware" })).toHaveAttribute(
      "rel",
      "noopener noreferrer",
    );
    expect(screen.getByRole("link", { name: "GamCare" })).toHaveAttribute(
      "href",
      "https://www.gamcare.org.uk/",
    );
    expect(screen.getByRole("link", { name: "GamCare" })).toHaveAttribute(
      "rel",
      "noopener noreferrer",
    );
    expect(screen.queryByRole("link", { name: /set up self-exclusion/i })).not.toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  it("offers the self-exclusion link to authenticated players on the RG page", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(refreshOk()));

    renderRouter("/responsible-gambling");

    expect(await screen.findByRole("link", { name: /set up self-exclusion/i })).toHaveAttribute(
      "href",
      "/self-exclusion",
    );
  });

  it.each(["SELF_EXCLUDED", "GAMSTOP_EXCLUDED"])(
    "clears the token and redirects to /responsible-gambling with an assertive banner on 403 %s",
    async (errorCode) => {
      vi.stubGlobal(
        "fetch",
        vi.fn((path: string) => {
          if (path === "/v1/auth/refresh") return Promise.resolve(refreshOk());
          if (path === "/v1/wallets/me") {
            return Promise.resolve(
              new Response(
                JSON.stringify({
                  walletId: "w-1",
                  playerId: "p-1",
                  balance: 10,
                  currency: "PLAY",
                  updatedAt: "2026-12-11T10:20:00Z",
                }),
                { status: 200, headers: { "Content-Type": "application/json" } },
              ),
            );
          }
          if (path.startsWith("/v1/wallets/me/transactions")) {
            return Promise.resolve(
              new Response(
                JSON.stringify({ items: [], page: 0, pageSize: 20, totalItems: 0, totalPages: 0 }),
                { status: 200, headers: { "Content-Type": "application/json" } },
              ),
            );
          }
          return Promise.resolve(
            new Response(JSON.stringify({ errorCode }), {
              status: 403,
              headers: { "Content-Type": "application/json" },
            }),
          );
        }),
      );

      const { router } = renderRouter("/wallet");
      await screen.findByRole("heading", { level: 1, name: "Play-Money Wallet" });
      expect(getStoredSession()?.accessToken).toBe("jwt-session");

      await act(async () => {
        await expect(apiRequest("GET", "/v1/players/me")).rejects.toBeInstanceOf(ApiError);
      });
      expect(getStoredSession()).toBeNull();
      await waitFor(() => expect(router.state.location.pathname).toBe("/responsible-gambling"));
      expect(router.state.location.search).toBe("");
      expect(await screen.findByRole("alert")).toHaveTextContent(/self-exclusion is now active/i);
    },
  );

  it("redirects to /responsible-gambling when a sibling tab broadcasts self-excluded", async () => {
    stubBroadcastChannel();
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(refreshOk()));

    const { router } = renderRouter("/wallet");
    await screen.findByRole("heading", { level: 1, name: "Play-Money Wallet" });

    const sibling = new FakeBroadcastChannel("casino-auth");
    await act(async () => {
      sibling.postMessage({ type: "self-excluded" });
    });

    await waitFor(() => expect(router.state.location.pathname).toBe("/responsible-gambling"));
    expect(await screen.findByRole("alert")).toHaveTextContent(/self-exclusion is now active/i);
    expect(screen.queryByRole("link", { name: /set up self-exclusion/i })).not.toBeInTheDocument();
    expect(getStoredSession()).toBeNull();
  });

  it("shows the session-expired banner when bounced from a protected route to login", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(refreshUnauthorized()));

    const { router } = renderRouter("/wallet");

    expect(
      await screen.findByText("Your session has expired. Please sign in again."),
    ).toBeInTheDocument();
    expect(router.state.location.pathname).toBe("/login");
    expect(screen.queryByText(/signed out in another tab/i)).not.toBeInTheDocument();
  });

  it("replaces the expired banner with the problem banner after a failed login", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn((path: string) =>
        path === "/v1/auth/refresh"
          ? Promise.resolve(refreshUnauthorized())
          : Promise.resolve(
              new Response(JSON.stringify({ errorCode: "INVALID_CREDENTIALS" }), {
                status: 401,
                headers: { "Content-Type": "application/json" },
              }),
            ),
      ),
    );

    renderRouter("/wallet");
    expect(
      await screen.findByText("Your session has expired. Please sign in again."),
    ).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText("Email or username"), {
      target: { value: "lucky_player" },
    });
    fireEvent.change(screen.getByLabelText("Password"), {
      target: { value: "WrongPass123!" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Sign In" }));

    expect(await screen.findByText("Invalid email/username or password.")).toBeInTheDocument();
    expect(screen.queryByText(/session has expired/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/signed out in another tab/i)).not.toBeInTheDocument();
  });

  it("shows the other-tab banner (not session-expired) after a cross-tab logout", async () => {
    stubBroadcastChannel();
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(refreshOk()));

    const { router } = renderRouter("/wallet");
    await screen.findByRole("heading", { level: 1, name: "Play-Money Wallet" });

    const sibling = new FakeBroadcastChannel("casino-auth");
    await act(async () => {
      sibling.postMessage({ type: "logged-out" });
    });

    await waitFor(() => expect(router.state.location.pathname).toBe("/login"));
    expect(
      await screen.findByText("You were signed out in another tab. Sign in again to continue."),
    ).toBeInTheDocument();
    expect(screen.queryByText(/session has expired/i)).not.toBeInTheDocument();
    expect(getStoredSession()).toBeNull();
  });

  it("shows no other-tab banner in a tab that never held a session", async () => {
    stubBroadcastChannel();
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(refreshUnauthorized()));

    const { router } = renderRouter("/");
    await screen.findByRole("link", { name: "Log In" });

    const sibling = new FakeBroadcastChannel("casino-auth");
    await act(async () => {
      sibling.postMessage({ type: "logged-out" });
      await router.navigate("/login");
    });

    expect(await screen.findByRole("heading", { name: "Sign In" })).toBeInTheDocument();
    expect(screen.queryByText(/signed out in another tab/i)).not.toBeInTheDocument();
  });

  it("renders a catch-all 404 inside the shell for unknown URLs", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(refreshUnauthorized()));

    renderRouter("/definitely-not-a-page");

    expect(
      await screen.findByRole("heading", { level: 1, name: "Page not found" }),
    ).toBeInTheDocument();
    expect(screen.getAllByRole("heading", { level: 1 })).toHaveLength(1);
    expect(screen.getByRole("banner")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /skip to main content/i })).toHaveAttribute(
      "href",
      "#main-content",
    );
    expect(screen.getByRole("link", { name: "Go to the lobby" })).toHaveAttribute("href", "/");
  });

  it("renders the production routes errorElement with landmarks when a route crashes", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(refreshUnauthorized()));
    const crash = vi.spyOn(console, "error").mockImplementation(() => undefined);
    function ThrowingPage(): never {
      throw new Error("boom");
    }
    expect(routes[0].errorElement).toBeDefined();
    const [rootRoute] = routes;
    const productionRoutes: RouteObject[] = [
      {
        element: rootRoute.element,
        errorElement: rootRoute.errorElement,
        children: [{ path: "/", element: <ThrowingPage /> }],
      },
    ];
    const router = createMemoryRouter(productionRoutes, { initialEntries: ["/"] });
    render(
      <AuthProvider>
        <RouterProvider router={router} />
      </AuthProvider>,
    );

    expect(
      await screen.findByRole("heading", { level: 1, name: "Something went wrong" }),
    ).toBeInTheDocument();
    expect(screen.getAllByRole("main")).toHaveLength(1);
    expect(screen.getByRole("banner")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /skip to main content/i })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Go to the lobby" })).toBeInTheDocument();
    expect(crash).toHaveBeenCalled();
  });
});
