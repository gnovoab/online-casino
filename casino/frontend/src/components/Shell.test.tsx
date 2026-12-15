import { readFileSync } from "node:fs";
import { join } from "node:path";
import { act, cleanup, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { renderRouter } from "../test/renderRouter";

class FakeResizeObserver {
  static instances: FakeResizeObserver[] = [];

  disconnected = false;
  observed: Element[] = [];

  constructor(private readonly callback: () => void) {
    FakeResizeObserver.instances.push(this);
  }

  observe(element: Element): void {
    this.observed.push(element);
  }

  disconnect(): void {
    this.disconnected = true;
  }

  trigger(): void {
    this.callback();
  }
}

const headerHeightVar = () =>
  document.documentElement.style.getPropertyValue("--casino-header-height");

function setHeaderHeight(element: Element, height: number): void {
  Object.defineProperty(element, "offsetHeight", { configurable: true, value: height });
}

describe("Shell header height for scroll padding (#85)", () => {
  afterEach(() => {
    cleanup();
    FakeResizeObserver.instances = [];
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    document.documentElement.style.removeProperty("--casino-header-height");
  });

  it("sets, updates, and cleans up --casino-header-height from the live header", async () => {
    vi.stubGlobal("ResizeObserver", FakeResizeObserver);
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(
        new Response(JSON.stringify({ errorCode: "INVALID_REFRESH_TOKEN" }), {
          status: 401,
          headers: { "Content-Type": "application/json" },
        }),
      ),
    );
    const { unmount } = renderRouter("/");

    const header = screen.getByRole("banner");
    const observer = FakeResizeObserver.instances.at(-1);
    expect(observer?.observed).toContain(header);

    setHeaderHeight(header, 213);
    act(() => observer?.trigger());
    expect(headerHeightVar()).toBe("213px");

    setHeaderHeight(header, 69);
    act(() => observer?.trigger());
    expect(headerHeightVar()).toBe("69px");
    expect(await screen.findByRole("link", { name: "Log In" })).toBeInTheDocument();

    unmount();
    expect(observer?.disconnected).toBe(true);
    expect(headerHeightVar()).toBe("");
  });

  it("falls back to window resize when ResizeObserver is unavailable", async () => {
    vi.stubGlobal("ResizeObserver", undefined);
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(
        new Response(JSON.stringify({ errorCode: "INVALID_REFRESH_TOKEN" }), {
          status: 401,
          headers: { "Content-Type": "application/json" },
        }),
      ),
    );
    const { unmount } = renderRouter("/");

    const header = screen.getByRole("banner");
    setHeaderHeight(header, 213);
    act(() => {
      window.dispatchEvent(new Event("resize"));
    });
    expect(headerHeightVar()).toBe("213px");

    unmount();
    expect(headerHeightVar()).toBe("");
  });

  it("declares scroll-padding/scroll-margin from the var with a pre-JS fallback", () => {
    const appCss = readFileSync(join(process.cwd(), "src/styles/app.css"), "utf8");
    const tokensCss = readFileSync(join(process.cwd(), "src/styles/tokens.css"), "utf8");

    expect(appCss).toContain("--casino-header-height: 69px");
    expect(appCss).toContain("scroll-padding-top: calc(var(--casino-header-height) + 16px)");
    expect(appCss).toContain("scroll-margin-top: calc(var(--casino-header-height) + 16px)");
    expect(appCss).not.toContain("scroll-margin-top: 4.5rem");
    expect(tokensCss).toContain("color-scheme: dark");
  });
});
