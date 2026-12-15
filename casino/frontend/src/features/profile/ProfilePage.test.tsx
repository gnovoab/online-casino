import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { setStoredSession } from "../../auth/sessionStore";
import { renderRouter } from "../../test/renderRouter";

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });

const tokenResponse = (lastLoginAt: string | null) =>
  json({ accessToken: "jwt-session", tokenType: "Bearer", expiresInSeconds: 900, lastLoginAt });

const PROFILE = {
  playerId: "8f9c2a1b-4c5d-4e6f-9a0b-1c2d3e4f5a6b",
  email: "jane@example.com",
  username: "lucky_player",
  firstName: "Jane",
  lastName: "Doe",
  status: "ACTIVE",
  createdAt: "2026-01-15T10:15:00Z",
};

function stubFetch(
  profile: () => Promise<Response>,
  lastLoginAt: string | null = "2026-12-01T09:00:00Z",
) {
  vi.stubGlobal(
    "fetch",
    vi.fn((path: string) => {
      if (path === "/v1/auth/refresh") return Promise.resolve(tokenResponse(lastLoginAt));
      if (path === "/v1/players/me") return profile();
      return Promise.resolve(json({}, 404));
    }),
  );
}

describe("ProfilePage", () => {
  afterEach(() => {
    cleanup();
    setStoredSession(null);
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("shows a single loading announcement while the profile loads", async () => {
    let resolveProfile: (res: Response) => void = () => undefined;
    const pending = new Promise<Response>((resolve) => {
      resolveProfile = resolve;
    });
    stubFetch(() => pending);

    renderRouter("/profile");

    expect(await screen.findByText("Loading profile")).toBeInTheDocument();
    expect(screen.getAllByRole("status")).toHaveLength(1);

    resolveProfile(json(PROFILE));
    expect(await screen.findByText("lucky_player")).toBeInTheDocument();
  });

  it("renders username, email, name, status, member since, and previous sign-in", async () => {
    stubFetch(() => Promise.resolve(json(PROFILE)));

    renderRouter("/profile");

    expect(await screen.findByText("lucky_player")).toBeInTheDocument();
    expect(screen.getByText("jane@example.com")).toBeInTheDocument();
    expect(screen.getByText("Jane Doe")).toBeInTheDocument();
    expect(screen.getByText("ACTIVE")).toBeInTheDocument();
    expect(screen.getByText("15 Jan 2026")).toBeInTheDocument();
    expect(screen.getByText("1 Dec 2026")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Manage Self-Exclusion" })).toHaveAttribute(
      "href",
      "/self-exclusion",
    );
    expect(screen.getByRole("link", { name: /responsible gambling & support/i })).toHaveAttribute(
      "href",
      "/responsible-gambling",
    );
  });

  it("tones the status badge danger for SELF_EXCLUDED profiles", async () => {
    stubFetch(() => Promise.resolve(json({ ...PROFILE, status: "SELF_EXCLUDED" })));

    renderRouter("/profile");

    expect(await screen.findByText("SELF_EXCLUDED")).toHaveClass("badge-danger");
  });

  it("shows First sign-in when the session has no lastLoginAt", async () => {
    stubFetch(() => Promise.resolve(json(PROFILE)), null);

    renderRouter("/profile");

    expect(await screen.findByText("First sign-in")).toBeInTheDocument();
  });

  it("keeps the error card mounted with Retry disabled while refetching, then loads", async () => {
    let calls = 0;
    let resolveRetry: (res: Response) => void = () => undefined;
    const retryResponse = new Promise<Response>((resolve) => {
      resolveRetry = resolve;
    });
    stubFetch(() => {
      calls += 1;
      return calls === 1
        ? Promise.resolve(json({ errorCode: "INTERNAL_ERROR" }, 500))
        : retryResponse;
    });

    renderRouter("/profile");

    expect(await screen.findByText("We couldn’t load your profile right now.")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Retry" }));

    const retry = screen.getByRole("button", { name: "Retry" });
    expect(retry).toBeDisabled();
    expect(retry).toHaveAttribute("aria-busy", "true");
    expect(screen.getByText("We couldn’t load your profile right now.")).toBeInTheDocument();
    expect(screen.queryByText("Loading profile")).not.toBeInTheDocument();

    resolveRetry(json(PROFILE));
    expect(await screen.findByText("lucky_player")).toBeInTheDocument();
    expect(calls).toBe(2);
  });

  it("redirects to responsible gambling without profile data on 403 exclusion", async () => {
    stubFetch(() => Promise.resolve(json({ errorCode: "SELF_EXCLUDED" }, 403)));

    const { router } = renderRouter("/profile");

    await waitFor(() => expect(router.state.location.pathname).toBe("/responsible-gambling"));
    expect(await screen.findByRole("alert")).toBeInTheDocument();
    expect(screen.queryByText("lucky_player")).not.toBeInTheDocument();
  });
});
