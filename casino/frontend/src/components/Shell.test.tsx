import { readFileSync } from "node:fs";
import { join } from "node:path";
import { act, cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { replaceStoredSession, setStoredSession } from "../auth/sessionStore";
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

describe("Shell live balance badge (#90)", () => {
  const json = (body: unknown, status = 200) =>
    new Response(JSON.stringify(body), {
      status,
      headers: { "Content-Type": "application/json" },
    });
  const walletBody = (balance: number) => ({
    walletId: "w-1",
    playerId: "p-1",
    balance,
    currency: "PLAY",
    updatedAt: "2026-12-11T10:20:00Z",
  });
  const tokenBody = (accessToken: string) =>
    json({ accessToken, tokenType: "Bearer", expiresInSeconds: 900, lastLoginAt: null });

  function stubAuthedFetch(wallet: () => Promise<Response>) {
    const fetchMock = vi.fn((path: string, init?: RequestInit) => {
      if (path === "/v1/auth/refresh") return Promise.resolve(tokenBody("jwt-session"));
      if (path === "/v1/wallets/me") return wallet();
      if (path.startsWith("/v1/wallets/me/transactions"))
        return Promise.resolve(
          json({ items: [], page: 0, pageSize: 20, totalItems: 0, totalPages: 0 }),
        );
      void init;
      return Promise.resolve(new Response(null, { status: 204 }));
    });
    vi.stubGlobal("fetch", fetchMock);
    return fetchMock;
  }

  const header = () => within(screen.getByRole("banner"));
  const walletCallCount = (fetchMock: ReturnType<typeof vi.fn>) =>
    fetchMock.mock.calls.filter(([path]) => path === "/v1/wallets/me").length;

  afterEach(() => {
    cleanup();
    setStoredSession(null);
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    document.documentElement.style.removeProperty("--casino-header-height");
  });

  it("renders the formatted balance as a polite live link to /wallet", async () => {
    stubAuthedFetch(() => Promise.resolve(json(walletBody(1250))));

    renderRouter("/");

    const badge = await screen.findByText("1,250.00 PLAY");
    expect(badge.closest("a")).toHaveAttribute("href", "/wallet");
    expect(badge.closest("a")).toHaveAttribute("aria-live", "polite");
  });

  it("never flashes the previous player's balance after a user switch", async () => {
    let resolveB: (res: Response) => void = () => undefined;
    const pendingB = new Promise<Response>((resolve) => {
      resolveB = resolve;
    });
    vi.stubGlobal(
      "fetch",
      vi.fn((path: string, init?: RequestInit) => {
        if (path === "/v1/auth/refresh") return Promise.resolve(tokenBody("jwt-session"));
        if (path === "/v1/wallets/me") {
          const auth = (init?.headers as Record<string, string> | undefined)?.Authorization;
          return auth === "Bearer jwt-b" ? pendingB : Promise.resolve(json(walletBody(100)));
        }
        return Promise.resolve(new Response(null, { status: 204 }));
      }),
    );

    renderRouter("/");
    expect(await screen.findByText("100.00 PLAY")).toBeInTheDocument();

    act(() => {
      replaceStoredSession({
        accessToken: "jwt-b",
        expiresAt: Date.now() + 900_000,
        lastLoginAt: null,
      });
    });
    expect(screen.queryByText("100.00 PLAY")).not.toBeInTheDocument();

    resolveB(json(walletBody(42.5)));
    expect(await screen.findByText("42.50 PLAY")).toBeInTheDocument();
    expect(screen.queryByText("100.00 PLAY")).not.toBeInTheDocument();
  });

  it("hides the badge instantly on logout", async () => {
    stubAuthedFetch(() => Promise.resolve(json(walletBody(250))));

    renderRouter("/wallet");
    expect(await header().findByText("250.00 PLAY")).toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: "Log Out" }));
    // Synchronous hide: the wipe lands before the logout POST settles.
    expect(screen.queryByText("250.00 PLAY")).not.toBeInTheDocument();

    await waitFor(() => expect(screen.queryByText("250.00 PLAY")).not.toBeInTheDocument());
    expect(screen.getByRole("link", { name: "Log In" })).toBeInTheDocument();
  });

  it("renders the guest header without a badge after a 403 exclusion wipe", async () => {
    stubAuthedFetch(() => Promise.resolve(json({ errorCode: "SELF_EXCLUDED" }, 403)));

    renderRouter("/");

    expect(await screen.findByRole("link", { name: "Log In" })).toBeInTheDocument();
    expect(screen.queryByText(/^\d[\d,]*\.\d{2} PLAY$/)).not.toBeInTheDocument();
  });

  it("hides the badge silently on wallet fetch failure", async () => {
    stubAuthedFetch(() => Promise.resolve(json({ errorCode: "INTERNAL_ERROR" }, 500)));

    renderRouter("/");

    expect(await screen.findByRole("link", { name: "Wallet" })).toBeInTheDocument();
    expect(screen.queryByText(/^\d[\d,]*\.\d{2} PLAY$/)).not.toBeInTheDocument();
  });

  it("hides the badge for a malformed currency value", async () => {
    stubAuthedFetch(() => Promise.resolve(json({ ...walletBody(10), currency: "" })));

    renderRouter("/");

    expect(await screen.findByRole("link", { name: "Wallet" })).toBeInTheDocument();
    expect(screen.queryByText(/10\.00/)).not.toBeInTheDocument();
  });

  it("hides the badge for a non-PLAY currency such as XXX", async () => {
    stubAuthedFetch(() => Promise.resolve(json({ ...walletBody(12.34), currency: "XXX" })));

    renderRouter("/");

    expect(await screen.findByRole("link", { name: "Wallet" })).toBeInTheDocument();
    expect(screen.queryByText(/12\.34/)).not.toBeInTheDocument();
    expect(screen.queryByText(/XXX/)).not.toBeInTheDocument();
  });

  it("shows the balance after a wallet 401 triggers refresh and replays with the new token", async () => {
    let refreshCalls = 0;
    const fetchMock = vi.fn((path: string, init?: RequestInit) => {
      if (path === "/v1/auth/refresh") {
        refreshCalls += 1;
        return Promise.resolve(tokenBody(refreshCalls === 1 ? "jwt-old" : "jwt-new"));
      }
      if (path === "/v1/wallets/me") {
        const auth = (init?.headers as Record<string, string> | undefined)?.Authorization;
        return auth === "Bearer jwt-new"
          ? Promise.resolve(json(walletBody(250)))
          : Promise.resolve(json({ errorCode: "TOKEN_EXPIRED" }, 401));
      }
      return Promise.resolve(new Response(null, { status: 204 }));
    });
    vi.stubGlobal("fetch", fetchMock);

    renderRouter("/wallet");

    expect(await header().findByText("250.00 PLAY")).toBeInTheDocument();
    const walletAuths = mockWalletAuth(fetchMock);
    // Both the header badge and the wallet page fetch the balance; after the
    // single-flight refresh every replay uses the rotated token.
    expect(new Set(walletAuths)).toEqual(new Set(["Bearer jwt-old", "Bearer jwt-new"]));
    expect(refreshCalls).toBe(2);
  });

  function mockWalletAuth(fetchMock: ReturnType<typeof vi.fn>): string[] {
    return fetchMock.mock.calls
      .filter(([path]) => path === "/v1/wallets/me")
      .map(([, init]) => (init?.headers as Record<string, string>).Authorization);
  }

  it("refetches on entering /profile and navigates via the badge link", async () => {
    const balances = [100, 250, 375];
    let index = 0;
    const fetchMock = stubAuthedFetch(() =>
      Promise.resolve(json(walletBody(balances[Math.min(index++, balances.length - 1)]))),
    );

    const { router } = renderRouter("/");
    expect(await screen.findByText("100.00 PLAY")).toBeInTheDocument();
    expect(walletCallCount(fetchMock)).toBe(1);

    fireEvent.click(screen.getByRole("link", { name: "Profile" }));
    expect(await screen.findByText("250.00 PLAY")).toBeInTheDocument();
    expect(walletCallCount(fetchMock)).toBe(2);

    fireEvent.click(header().getByText("250.00 PLAY"));
    await waitFor(() => expect(router.state.location.pathname).toBe("/wallet"));
    expect(await header().findByText("375.00 PLAY")).toBeInTheDocument();
    // Three header fetches plus the wallet page's own live balance fetch on /wallet.
    expect(walletCallCount(fetchMock)).toBe(4);
  });

  it("refetches on entering /wallet and on the balance-changed mutation event", async () => {
    const balances = [100, 250, 250, 375];
    let index = 0;
    const fetchMock = stubAuthedFetch(() =>
      Promise.resolve(json(walletBody(balances[Math.min(index++, balances.length - 1)]))),
    );

    renderRouter("/");
    expect(await header().findByText("100.00 PLAY")).toBeInTheDocument();
    expect(walletCallCount(fetchMock)).toBe(1);

    fireEvent.click(screen.getByRole("link", { name: "Wallet" }));
    expect(await header().findByText("250.00 PLAY")).toBeInTheDocument();
    // Header + wallet page both fetch on entering /wallet.
    expect(walletCallCount(fetchMock)).toBe(3);

    act(() => {
      window.dispatchEvent(new Event("casino:balance-changed"));
    });
    expect(await header().findByText("375.00 PLAY")).toBeInTheDocument();
    expect(walletCallCount(fetchMock)).toBe(4);
  });
});
