import { cleanup, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { setStoredSession } from "./auth/sessionStore";
import { mockFetch } from "./test/mockFetch";
import { renderRouter } from "./test/renderRouter";

describe("App shell", () => {
  afterEach(() => {
    cleanup();
    setStoredSession(null);
    vi.unstubAllGlobals();
  });

  it("renders the play-money lobby with guest navigation and accessible landmarks", async () => {
    // Refresh always fails as guest (mockFetch); the lobby catalog succeeds.
    mockFetch(200, {
      games: [
        {
          gameId: "hi-low",
          name: "Hi-Lo Card Game",
          category: "CASINO_GAME",
          status: "COMING_SOON",
          description: "Guess whether the next card is higher or lower than the current card.",
        },
      ],
    });
    renderRouter("/");
    expect(
      await screen.findByRole("heading", { level: 1, name: /casino lobby/i }),
    ).toBeInTheDocument();
    expect(screen.getAllByRole("heading", { level: 1 })).toHaveLength(1);
    expect(screen.getByRole("note")).toHaveTextContent(/no real money/i);
    expect(
      await screen.findByRole("heading", { level: 2, name: "Hi-Lo Card Game" }),
    ).toBeInTheDocument();
    expect(screen.queryByText(/walking skeleton|will be implemented/i)).not.toBeInTheDocument();
    expect(screen.getByRole("link", { name: /skip to main content/i })).toHaveAttribute(
      "href",
      "#main-content",
    );
    expect(screen.getByRole("banner")).toBeInTheDocument();
    expect(screen.getByRole("navigation", { name: "Primary" })).toBeInTheDocument();
    expect(screen.getByRole("main")).toHaveAttribute("id", "main-content");
    expect(screen.getByRole("contentinfo")).toHaveTextContent(/no monetary value/i);
    expect(await screen.findByRole("link", { name: "Log In" })).toHaveAttribute("href", "/login");
    expect(screen.getByRole("link", { name: "Register" })).toHaveAttribute("href", "/register");
    expect(screen.queryByRole("link", { name: "Wallet" })).not.toBeInTheDocument();
    expect(screen.queryByRole("link", { name: "Profile" })).not.toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Lobby" })).toHaveAttribute("aria-current", "page");
  });
});
