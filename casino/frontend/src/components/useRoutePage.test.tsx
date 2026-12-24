import { act, cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { setStoredSession } from "../auth/sessionStore";
import { mockFetch } from "../test/mockFetch";
import { renderRouter } from "../test/renderRouter";

const heading = (name: string) => screen.findByRole("heading", { level: 1, name });

describe("route page title and focus", () => {
  beforeEach(() => {
    mockFetch(200, { games: [] });
  });

  afterEach(() => {
    cleanup();
    setStoredSession(null);
    vi.unstubAllGlobals();
    document.title = "";
  });

  it("titles the first page from its heading without taking focus", async () => {
    renderRouter("/", true);
    await heading("Casino Lobby");

    expect(document.title).toBe("Casino Lobby — Online Casino");
    expect(document.body).toHaveFocus();
  });

  it("does not take focus when the first visit is redirected", async () => {
    renderRouter("/wallet", true);
    await heading("Sign In");

    expect(document.title).toBe("Sign In — Online Casino");
    expect(document.body).toHaveFocus();
  });

  it("retitles and focuses the heading after following a header link", async () => {
    renderRouter("/", true);
    await heading("Casino Lobby");
    const link = screen.getByRole("link", { name: "Responsible Gambling" });
    link.focus();

    fireEvent.click(link);

    const page = await heading("Responsible Gambling & Support");
    await waitFor(() => expect(page).toHaveFocus());
    expect(document.title).toBe("Responsible Gambling & Support — Online Casino");
  });

  it("focuses the heading of an unknown route", async () => {
    const { router } = renderRouter("/");
    await heading("Casino Lobby");

    await act(() => router.navigate("/nowhere"));

    const page = await heading("Page not found");
    await waitFor(() => expect(page).toHaveFocus());
    expect(document.title).toBe("Page not found — Online Casino");
  });

  it("leaves focus alone when only the query or hash changes", async () => {
    const { router } = renderRouter("/");
    await heading("Casino Lobby");
    const link = screen.getByRole("link", { name: "Lobby" });
    link.focus();

    await act(() => router.navigate("/?category=ALL#main-content"));

    expect(link).toHaveFocus();
  });

  it("waits for a late heading and does not pull focus from a control chosen meanwhile", async () => {
    setStoredSession({ accessToken: "t", expiresAt: Date.now() + 60_000, lastLoginAt: null });
    let release = () => {};
    const held = new Promise<void>((resolve) => (release = resolve));
    vi.stubGlobal("fetch", async (input: string) => {
      if (input === "/v1/players/me") await held;
      return new Response(JSON.stringify({ games: [] }), {
        status: input === "/v1/players/me" ? 500 : 200,
        headers: { "Content-Type": "application/json" },
      });
    });
    const { router } = renderRouter("/");
    await heading("Casino Lobby");

    await act(() => router.navigate("/profile"));
    expect(document.title).toBe("Online Casino — Play Money");
    const chosen = screen.getByRole("link", { name: "Responsible Gambling" });
    chosen.focus();
    await act(async () => release());

    await heading("Player Profile");
    await waitFor(() => expect(document.title).toBe("Player Profile — Online Casino"));
    expect(chosen).toHaveFocus();
  });
});
