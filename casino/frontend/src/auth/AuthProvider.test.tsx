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

describe("AuthProvider session lifecycle", () => {
  afterEach(() => {
    cleanup();
    setStoredSession(null);
    FakeBroadcastChannel.reset();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("restores session on mount via POST /v1/auth/refresh with X-Casino-Client: web and logs out", async () => {
    const fetchMock = vi.spyOn(globalThis, "fetch").mockImplementation((path) => {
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
      if (path === "/v1/auth/logout") return Promise.resolve(new Response(null, { status: 204 }));
      return Promise.resolve(
        new Response(
          JSON.stringify({
            accessToken: "jwt-restored",
            tokenType: "Bearer",
            expiresInSeconds: 900,
            lastLoginAt: "2026-12-14T16:00:00Z",
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        ),
      );
    });

    renderRouter("/");

    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Wallet" })).toBeInTheDocument();
    });
    expect(screen.queryByRole("link", { name: "Log In" })).not.toBeInTheDocument();

    expect(fetchMock).toHaveBeenNthCalledWith(
      1,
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
  });

  it("clears local session even when logout request fails", async () => {
    vi.spyOn(globalThis, "fetch")
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            accessToken: "jwt-restored",
            tokenType: "Bearer",
            expiresInSeconds: 900,
            lastLoginAt: null,
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        ),
      )
      .mockRejectedValueOnce(new Error("offline"));

    renderRouter("/");

    await waitFor(() => {
      expect(screen.getByRole("button", { name: "Log Out" })).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole("button", { name: "Log Out" }));

    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Log In" })).toBeInTheDocument();
    });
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
    vi.spyOn(globalThis, "fetch")
      .mockResolvedValueOnce(refreshOkResponse())
      .mockResolvedValueOnce(new Response(null, { status: 204 }));

    renderRouter("/wallet");
    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Wallet" })).toBeInTheDocument();
    });
    fireEvent.click(screen.getByRole("button", { name: "Log Out" }));

    expect(await screen.findByText("You have been signed out.")).toBeInTheDocument();
    expect(screen.queryByText(/session has expired/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/signed out in another tab/i)).not.toBeInTheDocument();
  });

  const jwtWithUsername = (username: string) => {
    const b64url = (s: string) =>
      btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
    return `${b64url(JSON.stringify({ alg: "RS256" }))}.${b64url(JSON.stringify({ username }))}.sig`;
  };

  it("shows the username from the access token claim in the header", async () => {
    vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          accessToken: jwtWithUsername("lucky_player"),
          tokenType: "Bearer",
          expiresInSeconds: 900,
          lastLoginAt: null,
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      ),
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
    vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(refreshOkResponse());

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
    vi.spyOn(globalThis, "fetch")
      .mockResolvedValueOnce(refreshOkResponse())
      .mockResolvedValueOnce(new Response(null, { status: 204 }));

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
    vi.spyOn(globalThis, "fetch").mockResolvedValue(refreshOkResponse());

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
    const fetchMock = vi.spyOn(globalThis, "fetch").mockImplementation((path) => {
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
      return Promise.resolve(
        new Response(
          JSON.stringify({
            accessToken: "jwt-strict",
            tokenType: "Bearer",
            expiresInSeconds: 900,
            lastLoginAt: null,
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        ),
      );
    });

    renderRouter("/", true);

    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Wallet" })).toBeInTheDocument();
    });
    expect(fetchMock.mock.calls.filter(([path]) => path === "/v1/auth/refresh")).toHaveLength(1);
  });
});
