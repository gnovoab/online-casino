import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { TransactionPageResponse } from "../../api/client";
import { getExcluded, getStoredSession, setStoredSession } from "../../auth/sessionStore";
import { renderRouter } from "../../test/renderRouter";
import { TransactionHistory } from "./TransactionHistory";

type WalletTransactionResponse = TransactionPageResponse["items"][number];

type Handler = (url: string, init?: RequestInit) => Response | Promise<Response> | undefined;

interface RecordedCall {
  url: string;
  method: string;
  headers: Record<string, string>;
}

const json = (body: unknown, status = 200, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", ...headers },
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

const WALLET = {
  walletId: "11111111-1111-4111-8111-111111111111",
  playerId: "22222222-2222-4222-8222-222222222222",
  balance: 250,
  currency: "PLAY" as const,
  updatedAt: "2026-12-11T10:20:00Z",
};

const txOf = (overrides: Partial<WalletTransactionResponse> = {}): WalletTransactionResponse => ({
  transactionId: "33333333-3333-4333-8333-333333333333",
  walletId: WALLET.walletId,
  type: "DEPOSIT",
  amount: 250,
  balanceAfter: 250,
  createdAt: "2026-12-11T10:20:00Z",
  ...overrides,
});

const pageOf = (
  items: WalletTransactionResponse[],
  overrides: Partial<TransactionPageResponse> = {},
): TransactionPageResponse => ({
  items,
  page: 0,
  pageSize: 20,
  totalItems: items.length,
  totalPages: items.length > 0 ? 1 : 0,
  ...overrides,
});

function stubHistoryFetch(handler: Handler) {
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

const transactionCalls = (calls: RecordedCall[]) =>
  calls.filter((call) => call.url.startsWith("/v1/wallets/me/transactions"));

const historyRegion = () =>
  screen
    .getByRole("heading", { level: 2, name: "Transaction History" })
    .closest("section") as HTMLElement;

function renderHistory() {
  return render(
    <>
      <input id="deposit-amount" aria-label="Deposit amount target" />
      <TransactionHistory />
    </>,
  );
}

describe("TransactionHistory", () => {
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

  it("renders a loading skeleton, then newest-first semantic history rows from the query", async () => {
    let resolvePage: (response: Response) => void = () => undefined;
    const pendingPage = new Promise<Response>((resolve) => {
      resolvePage = resolve;
    });
    const calls = stubHistoryFetch((url) =>
      url.startsWith("/v1/wallets/me/transactions") ? pendingPage : undefined,
    );
    const depositTx = txOf({
      transactionId: "t-deposit",
      type: "DEPOSIT",
      amount: 250,
      balanceAfter: 350,
      createdAt: "2026-12-11T10:20:00Z",
    });
    const withdrawalTx = txOf({
      transactionId: "t-withdrawal",
      type: "WITHDRAWAL",
      amount: 60,
      balanceAfter: 190,
      createdAt: "2026-12-12T09:05:00Z",
    });

    renderHistory();

    expect(screen.getByRole("region", { name: "Loading transaction history" })).toHaveAttribute(
      "aria-busy",
      "true",
    );
    expect(screen.getByText("Loading transaction history…")).toBeInTheDocument();

    resolvePage(json(pageOf([withdrawalTx, depositTx], { totalItems: 2, totalPages: 1 })));
    const table = await screen.findByRole("table", { name: "Transaction history" });
    for (const header of ["Date (UTC)", "Type", "Amount", "Balance After"]) {
      expect(within(table).getByRole("columnheader", { name: header })).toBeInTheDocument();
    }
    const rows = within(table.querySelector("tbody") as HTMLElement).getAllByRole("row");
    expect(rows[0]).toHaveTextContent("WITHDRAWAL");
    expect(rows[0]).toHaveTextContent("12 Dec 2026, 09:05 UTC");
    expect(rows[1]).toHaveTextContent("DEPOSIT");
    expect(within(table).getByText("WITHDRAWAL")).toHaveClass("badge-danger");
    expect(within(table).getByText("DEPOSIT")).toHaveClass("badge-success");
    expect(within(table).getByText("250.00 PLAY")).toBeInTheDocument();
    expect(within(table).getByText("190.00 PLAY")).toBeInTheDocument();
    expect(transactionCalls(calls)).toHaveLength(1);
    expect(transactionCalls(calls)[0].url).toBe("/v1/wallets/me/transactions?page=0&pageSize=20");
    expect(transactionCalls(calls)[0].headers.Authorization).toBe("Bearer jwt-wallet");
  });

  it("applies/clears filters and validates the date range inline before querying", async () => {
    const user = userEvent.setup();
    const depositTx = txOf({ transactionId: "t-deposit" });
    const withdrawalTx = txOf({
      transactionId: "t-withdrawal",
      type: "WITHDRAWAL",
      amount: 60,
      balanceAfter: 190,
      createdAt: "2026-12-12T09:05:00Z",
    });
    const calls = stubHistoryFetch((url) =>
      url.includes("type=DEPOSIT")
        ? json(pageOf([depositTx]))
        : json(pageOf([withdrawalTx, depositTx], { totalItems: 2, totalPages: 1 })),
    );

    renderHistory();
    await screen.findByRole("table", { name: "Transaction history" });
    const history = historyRegion();
    await user.selectOptions(within(history).getByLabelText("Type"), "DEPOSIT");
    fireEvent.change(within(history).getByLabelText("From (UTC)"), {
      target: { value: "2026-12-01T00:00" },
    });
    fireEvent.change(within(history).getByLabelText("To (UTC)"), {
      target: { value: "2026-12-31T23:59" },
    });
    await user.click(within(history).getByRole("button", { name: "Apply Filters" }));
    await waitFor(() => expect(transactionCalls(calls)).toHaveLength(2));
    const filterUrl = new URL(transactionCalls(calls)[1].url, "http://localhost");
    expect(filterUrl.searchParams.get("type")).toBe("DEPOSIT");
    expect(filterUrl.searchParams.get("from")).toBe("2026-12-01T00:00:00Z");
    expect(filterUrl.searchParams.get("to")).toBe("2026-12-31T23:59:00Z");
    expect(filterUrl.searchParams.get("page")).toBe("0");
    expect(filterUrl.searchParams.get("pageSize")).toBe("20");
    const filteredTable = await within(historyRegion()).findByRole("table", {
      name: "Transaction history",
    });
    expect(within(filteredTable).getByText("DEPOSIT")).toBeInTheDocument();
    expect(within(filteredTable).queryByText("WITHDRAWAL")).not.toBeInTheDocument();

    fireEvent.change(screen.getByLabelText("From (UTC)"), {
      target: { value: "2026-12-31T23:59" },
    });
    fireEvent.change(screen.getByLabelText("To (UTC)"), {
      target: { value: "2026-01-01T00:00" },
    });
    await user.click(screen.getByRole("button", { name: "Apply Filters" }));
    const filterAlert = await within(historyRegion()).findByRole("alert");
    expect(filterAlert).toHaveTextContent("Start date must be on or before end date.");
    expect(screen.getByLabelText("From (UTC)")).toHaveAttribute("aria-invalid", "true");
    expect(screen.getByLabelText("To (UTC)")).toHaveAttribute("aria-invalid", "true");
    expect(screen.getByLabelText("From (UTC)")).toHaveAttribute(
      "aria-describedby",
      "wallet-filter-error",
    );
    await waitFor(() => expect(filterAlert).toHaveFocus());
    expect(transactionCalls(calls)).toHaveLength(2);

    fireEvent.change(screen.getByLabelText("To (UTC)"), {
      target: { value: "2026-12-31T23:59" },
    });
    expect(within(historyRegion()).queryByRole("alert")).not.toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Clear Filters" }));
    await waitFor(() => expect(transactionCalls(calls)).toHaveLength(3));
    const clearedUrl = new URL(transactionCalls(calls)[2].url, "http://localhost");
    expect(clearedUrl.searchParams.get("type")).toBeNull();
    expect(clearedUrl.searchParams.get("from")).toBeNull();
    expect(clearedUrl.searchParams.get("to")).toBeNull();
    expect(clearedUrl.searchParams.get("page")).toBe("0");
    expect(screen.getByLabelText("Type")).toHaveValue("");
    expect(screen.getByLabelText("From (UTC)")).toHaveValue("");
    expect(screen.getByLabelText("To (UTC)")).toHaveValue("");
    expect(
      await within(historyRegion()).findByRole("table", { name: "Transaction history" }),
    ).toBeInTheDocument();
  });

  it("maps server INVALID_DATE_RANGE to the inline filter error with role alert", async () => {
    const user = userEvent.setup();
    let transactionCallsCount = 0;
    stubHistoryFetch((url) => {
      if (!url.startsWith("/v1/wallets/me/transactions")) return undefined;
      transactionCallsCount += 1;
      return transactionCallsCount === 1
        ? json(pageOf([txOf()]))
        : problem(400, "INVALID_DATE_RANGE");
    });

    renderHistory();
    await screen.findByRole("table", { name: "Transaction history" });
    await user.selectOptions(within(historyRegion()).getByLabelText("Type"), "WITHDRAWAL");
    await user.click(within(historyRegion()).getByRole("button", { name: "Apply Filters" }));

    const alert = await within(historyRegion()).findByRole("alert");
    expect(alert).toHaveTextContent("Start date must be on or before end date.");
    expect(alert).not.toHaveTextContent(/internal detail/);
    await waitFor(() => expect(alert).toHaveFocus());
    expect(within(historyRegion()).queryByRole("table")).not.toBeInTheDocument();
    expect(screen.getByLabelText("From (UTC)")).toHaveAttribute("aria-invalid", "true");
  });

  it("paginates with disabled boundaries and a polite page announcement", async () => {
    const user = userEvent.setup();
    const firstPage = [
      txOf({
        transactionId: "t-page-1a",
        type: "WITHDRAWAL",
        amount: 10,
        balanceAfter: 40,
        createdAt: "2026-12-12T09:05:00Z",
      }),
      txOf({
        transactionId: "t-page-1b",
        type: "DEPOSIT",
        amount: 50,
        balanceAfter: 50,
        createdAt: "2026-12-11T09:00:00Z",
      }),
    ];
    const secondPage = [
      txOf({
        transactionId: "t-page-2",
        type: "DEPOSIT",
        amount: 5,
        balanceAfter: 15,
        createdAt: "2026-12-01T09:00:00Z",
      }),
    ];
    const calls = stubHistoryFetch((url) => {
      if (!url.startsWith("/v1/wallets/me/transactions")) return undefined;
      const page = new URL(url, "http://localhost").searchParams.get("page");
      return page === "1"
        ? json(pageOf(secondPage, { page: 1, totalItems: 25, totalPages: 2 }))
        : json(pageOf(firstPage, { page: 0, totalItems: 25, totalPages: 2 }));
    });

    renderHistory();
    await screen.findByRole("table", { name: "Transaction history" });
    const nav = within(historyRegion()).getByRole("navigation", {
      name: "Transaction history pagination",
    });
    expect(within(nav).getByText("Page 1 of 2 (25 total)")).toHaveAttribute("aria-live", "polite");
    expect(within(nav).getByRole("button", { name: "Previous" })).toBeDisabled();
    expect(within(nav).getByRole("button", { name: "Next" })).toBeEnabled();

    await user.click(within(nav).getByRole("button", { name: "Next" }));
    await waitFor(() => expect(transactionCalls(calls)).toHaveLength(2));
    expect(transactionCalls(calls)[1].url).toContain("page=1");
    const secondNav = await within(historyRegion()).findByRole("navigation", {
      name: "Transaction history pagination",
    });
    expect(within(secondNav).getByText("Page 2 of 2 (25 total)")).toHaveAttribute(
      "aria-live",
      "polite",
    );
    expect(within(secondNav).getByRole("button", { name: "Previous" })).toBeEnabled();
    expect(within(secondNav).getByRole("button", { name: "Next" })).toBeDisabled();
    const secondTable = within(historyRegion()).getByRole("table", {
      name: "Transaction history",
    });
    expect(within(secondTable).getByText("5.00 PLAY")).toBeInTheDocument();
    expect(within(secondTable).queryByText("10.00 PLAY")).not.toBeInTheDocument();
  });

  it("shows the new-account empty state whose action focuses the Deposit amount input", async () => {
    const user = userEvent.setup();
    stubHistoryFetch((url) =>
      url.startsWith("/v1/wallets/me/transactions") ? json(pageOf([])) : undefined,
    );

    renderHistory();
    const emptyHeading = await within(historyRegion()).findByRole("heading", {
      level: 3,
      name: "No transactions yet. Make a simulated play-money deposit to get started.",
    });
    expect(emptyHeading).toBeInTheDocument();
    expect(
      within(historyRegion()).queryByRole("navigation", {
        name: "Transaction history pagination",
      }),
    ).not.toBeInTheDocument();

    await user.click(within(historyRegion()).getByRole("button", { name: "Make a Deposit" }));
    expect(screen.getByLabelText("Deposit amount target")).toHaveFocus();
  });

  it("shows the filtered empty state and its Clear Filters action resets the query", async () => {
    const user = userEvent.setup();
    const calls = stubHistoryFetch((url) => {
      if (!url.startsWith("/v1/wallets/me/transactions")) return undefined;
      return url.includes("type=WITHDRAWAL")
        ? json(pageOf([]))
        : json(pageOf([txOf({ transactionId: "t-deposit" })]));
    });

    renderHistory();
    await screen.findByRole("table", { name: "Transaction history" });
    await user.selectOptions(within(historyRegion()).getByLabelText("Type"), "WITHDRAWAL");
    await user.click(within(historyRegion()).getByRole("button", { name: "Apply Filters" }));

    const emptyHeading = await within(historyRegion()).findByRole("heading", {
      level: 3,
      name: "No transactions match your filters.",
    });
    const emptySection = emptyHeading.closest("section") as HTMLElement;
    await user.click(within(emptySection).getByRole("button", { name: "Clear Filters" }));
    await waitFor(() => expect(transactionCalls(calls)).toHaveLength(3));
    const lastUrl = new URL(transactionCalls(calls)[2].url, "http://localhost");
    expect(lastUrl.searchParams.get("type")).toBeNull();
    expect(lastUrl.searchParams.get("page")).toBe("0");
    expect(screen.getByLabelText("Type")).toHaveValue("");
    expect(
      await within(historyRegion()).findByRole("table", { name: "Transaction history" }),
    ).toBeInTheDocument();
  });

  it("shows a history error with Retry disabled while refetching, then recovers", async () => {
    const user = userEvent.setup();
    let transactionCallsCount = 0;
    let resolveRetry: (response: Response) => void = () => undefined;
    const retryResponse = new Promise<Response>((resolve) => {
      resolveRetry = resolve;
    });
    const calls = stubHistoryFetch((url) => {
      if (!url.startsWith("/v1/wallets/me/transactions")) return undefined;
      transactionCallsCount += 1;
      return transactionCallsCount === 1 ? problem(503, "SERVICE_UNAVAILABLE") : retryResponse;
    });

    renderHistory();
    const alert = await within(historyRegion()).findByRole("alert");
    expect(alert).toHaveTextContent("We couldn’t load your transaction history right now.");
    expect(alert).not.toHaveTextContent(/internal detail/);
    await user.click(within(historyRegion()).getByRole("button", { name: "Retry" }));
    await waitFor(() =>
      expect(within(historyRegion()).getByRole("button", { name: "Retry" })).toBeDisabled(),
    );
    expect(within(historyRegion()).getByRole("button", { name: "Retry" })).toHaveAttribute(
      "aria-busy",
      "true",
    );
    expect(within(historyRegion()).getByRole("alert")).toHaveTextContent(
      "We couldn’t load your transaction history right now.",
    );

    resolveRetry(json(pageOf([txOf({ transactionId: "t-after-retry" })])));
    const table = await within(historyRegion()).findByRole("table", {
      name: "Transaction history",
    });
    expect(within(table).getByText("DEPOSIT")).toBeInTheDocument();
    expect(within(historyRegion()).queryByRole("alert")).not.toBeInTheDocument();
    expect(transactionCalls(calls)).toHaveLength(2);
  });

  it("treats a malformed transaction history body as a load error", async () => {
    stubHistoryFetch((url) =>
      url.startsWith("/v1/wallets/me/transactions") ? json({ items: "not-an-array" }) : undefined,
    );

    renderHistory();

    expect(await within(historyRegion()).findByRole("alert")).toHaveTextContent(
      "We couldn’t load your transaction history right now.",
    );
    expect(within(historyRegion()).queryByRole("table")).not.toBeInTheDocument();
  });

  it("renders the protected /wallet page heading and history section", async () => {
    stubHistoryFetch((url) => {
      if (url === "/v1/wallets/me") return json(WALLET);
      if (url.startsWith("/v1/wallets/me/transactions")) return json(pageOf([]));
      return undefined;
    });

    renderRouter("/wallet");

    expect(
      await screen.findByRole("heading", { level: 1, name: "Play-Money Wallet" }),
    ).toBeInTheDocument();
    expect(
      screen.getByText("PLAY credits are for fun only and have no cash value."),
    ).toBeInTheDocument();
    expect(
      await screen.findByRole("heading", { level: 2, name: "Transaction History" }),
    ).toBeInTheDocument();
  });

  it("clears the session and redirects to responsible gambling on a 403 exclusion", async () => {
    stubHistoryFetch((url) => {
      if (url === "/v1/wallets/me") return json(WALLET);
      if (url.startsWith("/v1/wallets/me/transactions")) return problem(403, "SELF_EXCLUDED");
      return undefined;
    });

    const { router } = renderRouter("/wallet");

    await waitFor(() => expect(router.state.location.pathname).toBe("/responsible-gambling"));
    expect(await screen.findByRole("alert")).toHaveTextContent(/self-exclusion is now active/i);
    expect(getStoredSession()).toBeNull();
    expect(getExcluded()).toBe(true);
    expect(window.localStorage.length).toBe(0);
    expect(window.sessionStorage.length).toBe(0);
  });
});
