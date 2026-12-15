import { cleanup, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { setStoredSession } from "./auth/sessionStore";
import { renderRouter } from "./test/renderRouter";

describe("App shell", () => {
  afterEach(() => {
    cleanup();
    setStoredSession(null);
    vi.unstubAllGlobals();
  });

  it("renders the play-money lobby with guest navigation and accessible landmarks", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response(null, { status: 401 })));
    renderRouter("/");
    expect(
      await screen.findByRole("heading", { level: 1, name: /casino lobby/i }),
    ).toBeInTheDocument();
    expect(screen.getAllByRole("heading", { level: 1 })).toHaveLength(1);
    expect(screen.getByRole("note")).toHaveTextContent(/no real money/i);
    expect(screen.getByText(/games are coming soon/i)).toBeInTheDocument();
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
