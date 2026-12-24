import { act, cleanup, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { WalletResponse } from "../../api/client";
import { AuthProvider } from "../../auth/AuthProvider";
import { getExcluded, getStoredSession, setStoredSession } from "../../auth/sessionStore";
import { renderRouter } from "../../test/renderRouter";
import { WalletPage } from "./WalletPage";

type Handler = (url: string, init?: RequestInit) => Response | Promise<Response> | undefined;

interface RecordedCall {
  url: string;
  method: string;
  headers: Record<string, string>;
}

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });

const problem = (status: number, errorCode: string) =>
  json(
    {
      type: "about:blank",
      title: "Error",
      status,
      detail: "internal detail must not leak",
      errorCode,
    },
    status,
  );

const WALLET: WalletResponse = {
  walletId: "11111111-1111-4111-8111-111111111111",
  playerId: "22222222-2222-4222-8222-222222222222",
  balance: 250,
  currency: "PLAY",
  updatedAt: "2026-12-11T10:20:00Z",
};

const walletOf = (balance: number, overrides: Partial<WalletResponse> = {}): WalletResponse => ({
  ...WALLET,
  balance,
  ...overrides,
});

function stubWalletFetch(handler: Handler) {
  const calls: RecordedCall[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn((input: string | URL | Request, init?: RequestInit) => {
      const url =
        typeof input === "string"
          ? input
          : input instanceof URL
            ? input.pathname + input.search
            : input.url;
      if (url === "/v1/auth/refresh") {
        return Promise.resolve(json({ errorCode: "INVALID_REFRESH_TOKEN" }, 401));
      }
      calls.push({
        url,
        method: init?.method ?? "GET",
        headers: (init?.headers as Record<string, string> | undefined) ?? {},
      });
      const result = handler(url, init);
      if (result === undefined) return Promise.resolve(json({ errorCode: "NOT_FOUND" }, 404));
      return Promise.resolve(result);
    }),
  );
  return calls;
}

function renderWallet() {
  return render(
    <MemoryRouter>
      <AuthProvider>
        <WalletPage />
      </AuthProvider>
    </MemoryRouter>,
  );
}

const balanceSection = () => screen.getByRole("region", { name: "Balance Summary" });
const walletCalls = (calls: RecordedCall[]) =>
  calls.filter((call) => call.url === "/v1/wallets/me");

describe("WalletPage balance slice", () => {
  beforeEach(() => {
    setStoredSession({
      accessToken: "jwt-wallet",
      expiresAt: Date.now() + 900_000,
      lastLoginAt: null,
    });
  });

  afterEach(() => {
    cleanup();
    setStoredSession(null);
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    window.localStorage.clear();
    window.sessionStorage.clear();
  });

  it("renders a loading skeleton, then the live balance with polite updates and refreshes on demand", async () => {
    const user = userEvent.setup();
    let resolveWallet: (response: Response) => void = () => undefined;
    const pendingWallet = new Promise<Response>((resolve) => {
      resolveWallet = resolve;
    });
    let walletResponse: () => Promise<Response> = () => pendingWallet;
    const calls = stubWalletFetch((url) =>
      url === "/v1/wallets/me" ? walletResponse() : undefined,
    );

    renderWallet();

    expect(
      await screen.findByRole("heading", { level: 1, name: "Play-Money Wallet" }),
    ).toBeInTheDocument();
    expect(
      screen.getByText("PLAY credits are for fun only and have no cash value."),
    ).toBeInTheDocument();
    expect(
      within(balanceSection()).getByRole("region", { name: "Loading wallet balance" }),
    ).toHaveAttribute("aria-busy", "true");

    resolveWallet(json(walletOf(250)));
    const balance = await within(balanceSection()).findByText("250.00 PLAY");
    expect(balance).toHaveAttribute("aria-live", "polite");
    const updated = balanceSection().querySelector("time");
    expect(updated).toHaveAttribute("datetime", WALLET.updatedAt);
    expect(updated).toHaveAttribute("title", "11 Dec 2026, 10:20 UTC");
    expect(walletCalls(calls)).toHaveLength(1);
    expect(walletCalls(calls)[0].headers.Authorization).toBe("Bearer jwt-wallet");
    expect(window.localStorage.length).toBe(0);
    expect(window.sessionStorage.length).toBe(0);

    let resolveRefresh: (response: Response) => void = () => undefined;
    const refreshResponse = new Promise<Response>((resolve) => {
      resolveRefresh = resolve;
    });
    walletResponse = () => refreshResponse;
    await user.click(within(balanceSection()).getByRole("button", { name: "Refresh Balance" }));
    await waitFor(() =>
      expect(
        within(balanceSection()).getByRole("button", { name: "Refresh Balance" }),
      ).toBeDisabled(),
    );
    expect(
      within(balanceSection()).getByRole("button", { name: "Refresh Balance" }),
    ).toHaveAttribute("aria-busy", "true");
    expect(within(balanceSection()).getByText("250.00 PLAY")).toBeInTheDocument();

    resolveRefresh(json(walletOf(375)));
    expect(await within(balanceSection()).findByText("375.00 PLAY")).toBeInTheDocument();
    expect(walletCalls(calls)).toHaveLength(2);
  });

  it("shows a non-destructive balance error with Retry disabled while refetching, then recovers", async () => {
    const user = userEvent.setup();
    let walletCallsCount = 0;
    let resolveRetry: (response: Response) => void = () => undefined;
    const retryResponse = new Promise<Response>((resolve) => {
      resolveRetry = resolve;
    });
    const calls = stubWalletFetch((url) => {
      if (url !== "/v1/wallets/me") return undefined;
      walletCallsCount += 1;
      return walletCallsCount === 1 ? problem(503, "SERVICE_UNAVAILABLE") : retryResponse;
    });

    renderWallet();

    const alert = await within(balanceSection()).findByRole("alert");
    expect(alert).toHaveTextContent("We couldn’t load your balance right now.");
    expect(alert).not.toHaveTextContent(/internal detail/);
    await user.click(within(balanceSection()).getByRole("button", { name: "Retry" }));
    await waitFor(() =>
      expect(within(balanceSection()).getByRole("button", { name: "Retry" })).toBeDisabled(),
    );
    expect(within(balanceSection()).getByRole("button", { name: "Retry" })).toHaveAttribute(
      "aria-busy",
      "true",
    );
    expect(within(balanceSection()).getByRole("alert")).toHaveTextContent(
      "We couldn’t load your balance right now.",
    );

    resolveRetry(json(walletOf(42.5)));
    expect(await within(balanceSection()).findByText("42.50 PLAY")).toBeInTheDocument();
    expect(within(balanceSection()).queryByRole("alert")).not.toBeInTheDocument();
    expect(walletCalls(calls)).toHaveLength(2);
  });

  it("treats a malformed balance response as a load error", async () => {
    stubWalletFetch((url) =>
      url === "/v1/wallets/me" ? json({ accessToken: "not-a-wallet" }) : undefined,
    );

    renderWallet();

    expect(await within(balanceSection()).findByRole("alert")).toHaveTextContent(
      "We couldn’t load your balance right now.",
    );
    expect(within(balanceSection()).queryByText("not-a-wallet")).not.toBeInTheDocument();
  });

  it("shows a load error, not an endless skeleton, on a 403 that is not an exclusion", async () => {
    stubWalletFetch((url) => (url === "/v1/wallets/me" ? problem(403, "FORBIDDEN") : undefined));

    renderWallet();

    expect(await within(balanceSection()).findByRole("alert")).toHaveTextContent(
      "We couldn’t load your balance right now.",
    );
    expect(within(balanceSection()).getByRole("button", { name: "Retry" })).toBeEnabled();
    expect(
      within(balanceSection()).queryByRole("region", { name: "Loading wallet balance" }),
    ).not.toBeInTheDocument();
    expect(getStoredSession()).not.toBeNull();
  });

  it("refetches the page balance on casino:balance-changed", async () => {
    let balance = 250;
    const calls = stubWalletFetch((url) =>
      url === "/v1/wallets/me" ? json(walletOf(balance)) : undefined,
    );

    renderWallet();
    expect(await within(balanceSection()).findByText("250.00 PLAY")).toBeInTheDocument();

    balance = 375;
    act(() => {
      window.dispatchEvent(new Event("casino:balance-changed"));
    });

    expect(await within(balanceSection()).findByText("375.00 PLAY")).toBeInTheDocument();
    expect(walletCalls(calls)).toHaveLength(2);
  });

  it("clears the session and redirects to responsible gambling on a 403 exclusion", async () => {
    stubWalletFetch((url) =>
      url === "/v1/wallets/me" ? problem(403, "SELF_EXCLUDED") : undefined,
    );

    const { router } = renderRouter("/wallet");

    await waitFor(() => expect(router.state.location.pathname).toBe("/responsible-gambling"));
    expect(await screen.findByRole("alert")).toHaveTextContent(/self-exclusion is now active/i);
    expect(getStoredSession()).toBeNull();
    expect(getExcluded()).toBe(true);
    expect(window.localStorage.length).toBe(0);
    expect(window.sessionStorage.length).toBe(0);
  });
});
