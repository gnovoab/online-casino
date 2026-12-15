import { StrictMode } from "react";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import { App } from "../App";
import { AuthProvider } from "./AuthProvider";
import { setStoredSession } from "./sessionStore";

describe("AuthProvider session lifecycle", () => {
  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
    setStoredSession(null);
  });

  it("restores session on mount via POST /v1/auth/refresh with X-Casino-Client: web and logs out", async () => {
    const fetchMock = vi
      .spyOn(globalThis, "fetch")
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            accessToken: "jwt-restored",
            tokenType: "Bearer",
            expiresInSeconds: 900,
            lastLoginAt: "2026-12-14T16:00:00Z",
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        ),
      )
      .mockResolvedValueOnce(new Response(null, { status: 204 }));

    render(
      <MemoryRouter>
        <AuthProvider>
          <App />
        </AuthProvider>
      </MemoryRouter>,
    );

    await waitFor(() => {
      expect(screen.getByRole("status")).toHaveTextContent("Signed in");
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
    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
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

    render(
      <MemoryRouter>
        <AuthProvider>
          <App />
        </AuthProvider>
      </MemoryRouter>,
    );

    await waitFor(() => {
      expect(screen.getByRole("button", { name: "Log Out" })).toBeInTheDocument();
    });

    fireEvent.click(screen.getByRole("button", { name: "Log Out" }));

    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Log In" })).toBeInTheDocument();
    });
  });

  it("deduplicates boot refresh under React StrictMode so rotating refresh cookies are never reused", async () => {
    const fetchMock = vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(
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

    render(
      <StrictMode>
        <MemoryRouter>
          <AuthProvider>
            <App />
          </AuthProvider>
        </MemoryRouter>
      </StrictMode>,
    );

    await waitFor(() => {
      expect(screen.getByRole("status")).toHaveTextContent("Signed in");
    });
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });
});
