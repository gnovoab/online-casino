import { act, cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { FakeBroadcastChannel, stubBroadcastChannel } from "../test/fakeBroadcastChannel";
import { renderRouter } from "../test/renderRouter";
import {
  getExcluded,
  getSessionUsername,
  getStoredSession,
  setStoredSession,
} from "./sessionStore";

/**
 * URL-dispatching fetch stub: the lobby (`/`) now performs its real public
 * catalog fetch on mount (child effect runs before this provider's bootstrap
 * refresh), so order-based `mockResolvedValueOnce` queues would feed the
 * refresh response to the catalog. Dispatch by URL instead; lobby requests
 * get an empty catalog.
 */
function authFetchMock(
  refresh: () => Promise<Response>,
  logout: () => Promise<Response>,
  login?: () => Promise<Response>,
) {
  return vi.spyOn(globalThis, "fetch").mockImplementation((input) => {
    const url =
      typeof input === "string" ? input : input instanceof URL ? input.pathname : input.url;
    if (url === "/v1/auth/refresh") return refresh();
    if (url === "/v1/auth/logout") return logout();
    if (url === "/v1/auth/login" && login) return login();
    if (url === "/v1/wallets/me") {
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
    if (url === "/v1/players/me") {
      return Promise.resolve(
        new Response(
          JSON.stringify({
            playerId: "8f9c2a1b-4c5d-4e6f-9a0b-1c2d3e4f5a6b",
            email: "jane@example.com",
            username: "lucky_player",
            firstName: "Jane",
            lastName: "Doe",
            status: "ACTIVE",
            createdAt: "2026-01-15T10:15:00Z",
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        ),
      );
    }
    // S-2: only the lobby catalog gets the empty-catalog fallback; any
    // other unmatched URL fails loudly instead of silently succeeding.
    if (url === "/v1/lobby/games" || url.startsWith("/v1/lobby/games?")) {
      return Promise.resolve(
        new Response(JSON.stringify({ games: [] }), {
          status: 200,
          headers: { "Content-Type": "application/json" },
        }),
      );
    }
    throw new Error(`Unexpected fetch in authFetchMock: ${url}`);
  });
}

describe("AuthProvider session lifecycle", () => {
  afterEach(() => {
    cleanup();
    setStoredSession(null);
    FakeBroadcastChannel.reset();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("restores session on mount via POST /v1/auth/refresh with X-Casino-Client: web and logs out", async () => {
    const fetchMock = authFetchMock(
      () =>
        Promise.resolve(
          new Response(
            JSON.stringify({
              accessToken: "jwt-restored",
              tokenType: "Bearer",
              expiresInSeconds: 900,
              lastLoginAt: "2026-12-14T16:00:00Z",
            }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          ),
        ),
      () => Promise.resolve(new Response(null, { status: 204 })),
    );

    renderRouter("/");

    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Wallet" })).toBeInTheDocument();
    });
    expect(screen.queryByRole("link", { name: "Log In" })).not.toBeInTheDocument();

    expect(fetchMock).toHaveBeenCalledWith(
      "/v1/auth/refresh",
      expect.objectContaining({
        method: "POST",
        credentials: "include",
        headers: expect.objectContaining({ "X-Casino-Client": "web" }),
      }),
    );

    fireEvent.click(screen.getByRole("button", { name: "Log Out" }));

    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Log In" })).toBeInTheDocument();
    });
    expect(fetchMock).toHaveBeenCalledWith(
      "/v1/auth/logout",
      expect.objectContaining({
        method: "POST",
        credentials: "include",
        headers: expect.objectContaining({ "X-Casino-Client": "web" }),
      }),
    );
    expect(
      fetchMock.mock.calls.filter(([input]) => String(input).includes("/v1/auth/logout")),
    ).toHaveLength(1);
  });

  it("clears local session even when logout request fails from a protected route", async () => {
    authFetchMock(
      () =>
        Promise.resolve(
          new Response(
            JSON.stringify({
              accessToken: "jwt-restored",
              tokenType: "Bearer",
              expiresInSeconds: 900,
              lastLoginAt: null,
            }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          ),
        ),
      () => Promise.reject(new Error("offline")),
    );

    const { router } = renderRouter("/profile");
    expect(
      await screen.findByRole("heading", { level: 1, name: "Player Profile" }),
    ).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Log Out" }));

    await waitFor(() => expect(router.state.location.pathname).toBe("/"));
    expect(await screen.findByText("You have been signed out.")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Log In" })).toBeInTheDocument();

    await act(async () => {
      await router.navigate("/wallet");
    });
    await waitFor(() => expect(router.state.location.pathname).toBe("/login"));
    expect(router.state.location.search).toBe("?returnTo=%2Fwallet");
  });

  const refreshOkResponse = () =>
    new Response(
      JSON.stringify({
        accessToken: "jwt-restored",
        tokenType: "Bearer",
        expiresInSeconds: 900,
        lastLoginAt: null,
      }),
      { status: 200, headers: { "Content-Type": "application/json" } },
    );

  it("shows the signed-out confirmation on the lobby after explicit logout", async () => {
    authFetchMock(
      () => Promise.resolve(refreshOkResponse()),
      () => Promise.resolve(new Response(null, { status: 204 })),
    );

    renderRouter("/wallet");
    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Wallet" })).toBeInTheDocument();
    });
    fireEvent.click(screen.getByRole("button", { name: "Log Out" }));

    expect(await screen.findByText("You have been signed out.")).toBeInTheDocument();
    expect(screen.queryByText(/session has expired/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/signed out in another tab/i)).not.toBeInTheDocument();
  });

  it("lands on / with the signed-out banner when logout clears a protected route (#96)", async () => {
    let resolveLogout: (response: Response) => void = () => undefined;
    const logoutPending = new Promise<Response>((resolve) => {
      resolveLogout = resolve;
    });
    authFetchMock(
      () => Promise.resolve(refreshOkResponse()),
      () => logoutPending,
    );

    const { router } = renderRouter("/profile");
    expect(
      await screen.findByRole("heading", { level: 1, name: "Player Profile" }),
    ).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Log Out" }));
    // Session clearing stays immediate and always works, but the protected-route
    // guard must not race the intentional logout into /login?returnTo=/profile.
    expect(getStoredSession()).toBeNull();
    await act(async () => {
      await Promise.resolve();
    });
    expect(router.state.location.pathname).toBe("/profile");
    expect(router.state.location.search).toBe("");
    expect(screen.queryByText(/session has expired/i)).not.toBeInTheDocument();

    resolveLogout(new Response(null, { status: 204 }));
    await waitFor(() => expect(router.state.location.pathname).toBe("/"));
    expect(router.state.location.search).toBe("");
    expect(await screen.findByText("You have been signed out.")).toBeInTheDocument();
    expect(screen.queryByText(/session has expired/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/signed out in another tab/i)).not.toBeInTheDocument();

    // Once landed, the suppression is cleared: a later guest visit to a
    // protected route redirects to /login as usual.
    await act(async () => {
      await router.navigate("/wallet");
    });
    await waitFor(() => expect(router.state.location.pathname).toBe("/login"));
    expect(router.state.location.search).toBe("?returnTo=%2Fwallet");
  });

  it("keeps a re-login that lands while logout is pending and suppresses stale signed-out navigation (#96)", async () => {
    let resolveLogout: (response: Response) => void = () => undefined;
    const logoutPending = new Promise<Response>((resolve) => {
      resolveLogout = resolve;
    });
    const fetchMock = authFetchMock(
      () => Promise.resolve(refreshOkResponse()),
      () => logoutPending,
      () =>
        Promise.resolve(
          new Response(
            JSON.stringify({
              accessToken: "jwt-relogin",
              tokenType: "Bearer",
              expiresInSeconds: 900,
              lastLoginAt: null,
            }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          ),
        ),
    );

    const { router } = renderRouter("/profile");
    expect(
      await screen.findByRole("heading", { level: 1, name: "Player Profile" }),
    ).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Log Out" }));
    expect(getStoredSession()).toBeNull();
    await screen.findByRole("link", { name: "Log In" });

    await act(async () => {
      await router.navigate("/login");
    });
    expect(await screen.findByRole("heading", { level: 1, name: "Sign In" })).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText("Email or username"), {
      target: { value: "lucky_player" },
    });
    fireEvent.change(screen.getByLabelText("Password"), {
      target: { value: "StrongPass123!" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Sign In" }));

    // Login must wait for the pending logout request so a late logout response
    // cannot clear the fresh refresh cookie.
    expect(fetchMock.mock.calls.some(([input]) => String(input) === "/v1/auth/login")).toBe(false);

    resolveLogout(new Response(null, { status: 204 }));
    await waitFor(() => expect(router.state.location.pathname).toBe("/"));
    await waitFor(() => expect(getStoredSession()?.accessToken).toBe("jwt-relogin"));
    expect(screen.queryByText("You have been signed out.")).not.toBeInTheDocument();
    expect(screen.queryByText(/session has expired/i)).not.toBeInTheDocument();

    await act(async () => {
      await router.navigate("/wallet");
    });
    await waitFor(() => expect(router.state.location.pathname).toBe("/wallet"));
  });

  const jwtWithUsername = (username: string) => {
    const b64url = (s: string) =>
      btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
    return `${b64url(JSON.stringify({ alg: "RS256" }))}.${b64url(JSON.stringify({ username }))}.sig`;
  };

  it("shows the username from the access token claim in the header", async () => {
    // CR-2: URL dispatch (authFetchMock) instead of a mockResolvedValueOnce
    // queue — on `/` the lobby's catalog fetch runs before the bootstrap
    // refresh and would consume the queued refresh response.
    authFetchMock(
      () =>
        Promise.resolve(
          new Response(
            JSON.stringify({
              accessToken: jwtWithUsername("lucky_player"),
              tokenType: "Bearer",
              expiresInSeconds: 900,
              lastLoginAt: null,
            }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          ),
        ),
      () => Promise.resolve(new Response(null, { status: 204 })),
    );

    renderRouter("/");

    expect(await screen.findByText("lucky_player")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Wallet" })).toBeInTheDocument();
  });

  it("returns null username (never throws) for a malformed stored token", () => {
    setStoredSession({
      accessToken: undefined as unknown as string,
      expiresAt: Date.now() + 900_000,
      lastLoginAt: null,
    });
    expect(() => getSessionUsername()).not.toThrow();
    expect(getSessionUsername()).toBeNull();
  });

  it("omits the header username for an opaque token without a username claim", async () => {
    // CR-2: URL dispatch — see shows-username test above.
    authFetchMock(
      () => Promise.resolve(refreshOkResponse()),
      () => Promise.resolve(new Response(null, { status: 204 })),
    );

    renderRouter("/");

    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Wallet" })).toBeInTheDocument();
    });
    expect(screen.queryByText("lucky_player")).not.toBeInTheDocument();
  });

  it("broadcasts a token-free logged-out event to sibling tabs on logout", async () => {
    stubBroadcastChannel();
    const sibling = new FakeBroadcastChannel("casino-auth");
    const received: unknown[] = [];
    sibling.addEventListener("message", (event) => received.push(event.data));
    authFetchMock(
      () => Promise.resolve(refreshOkResponse()),
      () => Promise.resolve(new Response(null, { status: 204 })),
    );

    renderRouter("/");
    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Wallet" })).toBeInTheDocument();
    });
    fireEvent.click(screen.getByRole("button", { name: "Log Out" }));
    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Log In" })).toBeInTheDocument();
    });
    expect(received).toEqual([{ type: "logged-out" }]);
  });

  it("clears the local session when a sibling tab broadcasts logged-out or self-excluded", async () => {
    stubBroadcastChannel();
    const fetchMock = vi.spyOn(globalThis, "fetch").mockResolvedValue(refreshOkResponse());

    renderRouter("/wallet");
    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Wallet" })).toBeInTheDocument();
    });
    const sibling = new FakeBroadcastChannel("casino-auth");
    act(() => {
      sibling.postMessage({ type: "logged-out" });
    });
    expect(getStoredSession()).toBeNull();
    expect(fetchMock.mock.calls.filter(([path]) => path === "/v1/auth/refresh")).toHaveLength(1);

    act(() => {
      setStoredSession({
        accessToken: "jwt-again",
        expiresAt: Date.now() + 900_000,
        lastLoginAt: null,
      });
    });
    act(() => {
      sibling.postMessage({ type: "self-excluded" });
    });
    expect(getStoredSession()).toBeNull();
    expect(getExcluded()).toBe(true);
  });

  it("ignores unknown or malformed channel messages", async () => {
    stubBroadcastChannel();
    authFetchMock(
      () => Promise.resolve(refreshOkResponse()),
      () => Promise.resolve(new Response(null, { status: 204 })),
    );

    renderRouter("/");
    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Wallet" })).toBeInTheDocument();
    });
    const sibling = new FakeBroadcastChannel("casino-auth");
    act(() => {
      sibling.postMessage({ type: "session-updated", accessToken: "jwt-foreign" });
      sibling.postMessage(null);
      sibling.postMessage("logged-out");
    });
    expect(screen.getByRole("link", { name: "Wallet" })).toBeInTheDocument();
    expect(getStoredSession()?.accessToken).toBe("jwt-restored");
  });

  it("deduplicates boot refresh under React StrictMode so rotating refresh cookies are never reused", async () => {
    const fetchMock = authFetchMock(
      () =>
        Promise.resolve(
          new Response(
            JSON.stringify({
              accessToken: "jwt-strict",
              tokenType: "Bearer",
              expiresInSeconds: 900,
              lastLoginAt: null,
            }),
            { status: 200, headers: { "Content-Type": "application/json" } },
          ),
        ),
      () => Promise.resolve(new Response(null, { status: 204 })),
    );

    renderRouter("/", true);

    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Wallet" })).toBeInTheDocument();
    });
    // Exactly one refresh despite StrictMode double effects (the lobby's own
    // public catalog fetch on `/` is a separate request and not counted here).
    const refreshCalls = fetchMock.mock.calls.filter(([input]) =>
      String(input).includes("/v1/auth/refresh"),
    );
    expect(refreshCalls).toHaveLength(1);
  });
});
