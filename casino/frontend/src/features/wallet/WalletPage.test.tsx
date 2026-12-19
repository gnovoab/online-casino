import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type {
  TransactionPageResponse,
  WalletResponse,
  WalletTransactionResponse,
} from "../../api/client";
import { AuthProvider } from "../../auth/AuthProvider";
import { getExcluded, getStoredSession, setStoredSession } from "../../auth/sessionStore";
import { renderRouter } from "../../test/renderRouter";
import { WalletPage } from "./WalletPage";

type Handler = (url: string, init?: RequestInit) => Response | Promise<Response> | undefined;

interface RecordedCall {
  url: string;
  method: string;
  headers: Record<string, string>;
  body: unknown;
}

const json = (body: unknown, status = 200, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", ...headers },
  });

const problemBody = (status: number, errorCode: string, extra: Record<string, unknown> = {}) => ({
  type: "about:blank",
  title: "Error",
  status,
  detail: "internal detail must not leak",
  errorCode,
  ...extra,
});

const problem = (
  status: number,
  errorCode: string,
  extra: Record<string, unknown> = {},
  headers: Record<string, string> = {},
) => json(problemBody(status, errorCode, extra), status, headers);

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

function baseHandler(
  overrides: {
    wallet?: () => Response | Promise<Response>;
    transactions?: (url: string) => Response | Promise<Response>;
    deposit?: (init?: RequestInit) => Response | Promise<Response>;
    withdraw?: (init?: RequestInit) => Response | Promise<Response>;
  } = {},
): Handler {
  return (url, init) => {
    const method = init?.method ?? "GET";
    if (url === "/v1/wallets/me" && method === "GET")
      return overrides.wallet ? overrides.wallet() : json(walletOf(250));
    if (url.startsWith("/v1/wallets/me/transactions"))
      return overrides.transactions ? overrides.transactions(url) : json(pageOf([]));
    if (url === "/v1/wallets/me/deposits" && method === "POST")
      return overrides.deposit
        ? overrides.deposit(init)
        : json(txOf({ transactionId: "t-deposit" }));
    if (url === "/v1/wallets/me/withdrawals" && method === "POST")
      return overrides.withdraw
        ? overrides.withdraw(init)
        : json(
            txOf({
              transactionId: "t-withdrawal",
              type: "WITHDRAWAL",
              amount: 60,
              balanceAfter: 190,
            }),
          );
    return undefined;
  };
}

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
        body: typeof init?.body === "string" ? JSON.parse(init.body) : undefined,
      });
      const result = handler(url, init);
      if (result === undefined) return Promise.resolve(json({ errorCode: "NOT_FOUND" }, 404));
      return Promise.resolve(result);
    }),
  );
  return calls;
}

const walletAndTransactions = (calls: RecordedCall[]) => ({
  wallets: calls.filter((call) => call.url === "/v1/wallets/me"),
  transactions: calls.filter((call) => call.url.startsWith("/v1/wallets/me/transactions")),
});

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
const depositSection = () => screen.getByRole("region", { name: "Simulated Deposit" });
const withdrawSection = () => screen.getByRole("region", { name: "Simulated Withdrawal" });
const historySection = () => screen.getByRole("region", { name: "Transaction History" });

const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

describe("WalletPage", () => {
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

  it("renders loading skeletons, then the live balance with polite updates and refreshes on demand", async () => {
    const user = userEvent.setup();
    let resolveWallet: (response: Response) => void = () => undefined;
    const pendingWallet = new Promise<Response>((resolve) => {
      resolveWallet = resolve;
    });
    let resolveHistory: (response: Response) => void = () => undefined;
    const pendingHistory = new Promise<Response>((resolve) => {
      resolveHistory = resolve;
    });
    let walletResponse: () => Promise<Response> = () => pendingWallet;
    const calls = stubWalletFetch(
      baseHandler({ wallet: () => walletResponse(), transactions: () => pendingHistory }),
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
    expect(
      within(historySection()).getByRole("region", { name: "Loading transaction history" }),
    ).toHaveAttribute("aria-busy", "true");

    resolveWallet(json(walletOf(250)));
    const balance = await within(balanceSection()).findByText("250.00 PLAY");
    expect(balance).toHaveAttribute("aria-live", "polite");
    const updated = balanceSection().querySelector("time");
    expect(updated).toHaveAttribute("datetime", WALLET.updatedAt);
    expect(updated).toHaveAttribute("title", "11 Dec 2026, 10:20 UTC");

    resolveHistory(json(pageOf([])));
    expect(
      await within(historySection()).findByRole("heading", {
        level: 3,
        name: /No transactions yet/,
      }),
    ).toBeInTheDocument();
    expect(historySection()).not.toHaveAttribute("aria-busy", "true");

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
    const { wallets, transactions } = walletAndTransactions(calls);
    expect(wallets).toHaveLength(2);
    expect(transactions).toHaveLength(1);
  });

  it("shows a non-destructive balance error with Retry disabled while refetching, then recovers", async () => {
    const user = userEvent.setup();
    let walletCalls = 0;
    let resolveRetry: (response: Response) => void = () => undefined;
    const retryResponse = new Promise<Response>((resolve) => {
      resolveRetry = resolve;
    });
    const calls = stubWalletFetch(
      baseHandler({
        wallet: () => {
          walletCalls += 1;
          return walletCalls === 1 ? problem(503, "SERVICE_UNAVAILABLE") : retryResponse;
        },
      }),
    );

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

    resolveRetry(json(walletOf(42.5)));
    expect(await within(balanceSection()).findByText("42.50 PLAY")).toBeInTheDocument();
    expect(within(balanceSection()).queryByRole("alert")).not.toBeInTheDocument();
    expect(walletAndTransactions(calls).wallets).toHaveLength(2);
  });

  it("treats a malformed balance response as a load error", async () => {
    stubWalletFetch(baseHandler({ wallet: () => json({ accessToken: "not-a-wallet" }) }));

    renderWallet();

    expect(await within(balanceSection()).findByRole("alert")).toHaveTextContent(
      "We couldn’t load your balance right now.",
    );
    expect(within(balanceSection()).queryByText("not-a-wallet")).not.toBeInTheDocument();
  });

  it("validates deposit amounts client-side without sending a request and focuses the amount input", async () => {
    const user = userEvent.setup();
    const calls = stubWalletFetch(baseHandler({ wallet: () => json(walletOf(250)) }));

    renderWallet();
    await within(balanceSection()).findByText("250.00 PLAY");

    const deposit = depositSection();
    const input = within(deposit).getByLabelText("Amount (PLAY)");
    const submit = within(deposit).getByRole("button", { name: "Deposit Play-Money" });
    const cases: [string, string][] = [
      ["", "Enter an amount in PLAY credits."],
      ["abc", "Enter an amount using numbers, e.g. 25.00."],
      ["-5.00", "Enter an amount using numbers, e.g. 25.00."],
      ["10.999", "Amount can have at most 2 decimal places."],
      ["0.00", "Amount must be between 1.00 and 10,000.00 PLAY."],
      ["10000.01", "Amount must be between 1.00 and 10,000.00 PLAY."],
    ];
    for (const [raw, message] of cases) {
      await user.clear(input);
      if (raw) await user.type(input, raw);
      await user.click(submit);
      expect(within(deposit).getByText(message)).toBeInTheDocument();
      expect(input).toHaveAttribute("aria-invalid", "true");
      expect(input).toHaveFocus();
    }
    expect(input).toHaveAccessibleDescription(/1\.00 to 10,000\.00 PLAY/);
    expect(calls.filter((call) => call.method === "POST")).toHaveLength(0);
  });

  it("deposits with a UUID v4 Idempotency-Key, guards double-submit, and updates balance and history", async () => {
    const user = userEvent.setup();
    let balance = 100;
    let historyItems: WalletTransactionResponse[] = [];
    let resolvePost: (response: Response) => void = () => undefined;
    const pendingPost = new Promise<Response>((resolve) => {
      resolvePost = resolve;
    });
    const calls = stubWalletFetch((url, init) => {
      const method = init?.method ?? "GET";
      if (url === "/v1/wallets/me" && method === "GET") return json(walletOf(balance));
      if (url.startsWith("/v1/wallets/me/transactions")) return json(pageOf(historyItems));
      if (url === "/v1/wallets/me/deposits" && method === "POST") return pendingPost;
      return undefined;
    });
    const balanceChanged = vi.fn();
    window.addEventListener("casino:balance-changed", balanceChanged);

    renderWallet();
    expect(await within(balanceSection()).findByText("100.00 PLAY")).toBeInTheDocument();

    const deposit = depositSection();
    const input = within(deposit).getByLabelText("Amount (PLAY)");
    await user.type(input, "250.00");
    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));

    const processing = await within(deposit).findByRole("button", { name: "Processing..." });
    expect(processing).toBeDisabled();
    expect(processing).toHaveAttribute("aria-busy", "true");
    expect(input).toBeDisabled();
    fireEvent.submit(processing.closest("form") as HTMLFormElement);

    const posts = calls.filter((call) => call.url === "/v1/wallets/me/deposits");
    expect(posts).toHaveLength(1);
    expect(posts[0].method).toBe("POST");
    expect(posts[0].body).toEqual({ amount: 250 });
    expect(posts[0].headers["Idempotency-Key"]).toMatch(UUID_V4);
    expect(posts[0].headers.Authorization).toBe("Bearer jwt-wallet");

    balance = 350;
    historyItems = [
      txOf({
        transactionId: "t-deposit",
        amount: 250,
        balanceAfter: 350,
        createdAt: "2026-12-11T10:30:00Z",
      }),
    ];
    const applied = historyItems[0];
    resolvePost(json(applied));

    expect(
      await within(deposit).findByText(
        "Deposit of 250.00 PLAY applied. Balance is now 350.00 PLAY.",
      ),
    ).toBeInTheDocument();
    expect(within(deposit).getByRole("status")).toHaveTextContent(
      "Deposit of 250.00 PLAY applied. Balance is now 350.00 PLAY.",
    );
    expect(input).toHaveValue("");
    expect(await within(balanceSection()).findByText("350.00 PLAY")).toBeInTheDocument();
    const table = await within(historySection()).findByRole("table", {
      name: "Transaction history",
    });
    expect(within(table).getByText("DEPOSIT")).toBeInTheDocument();
    expect(balanceChanged).toHaveBeenCalledTimes(1);
    expect(window.localStorage.length).toBe(0);
    expect(window.sessionStorage.length).toBe(0);
    await waitFor(() => expect(walletAndTransactions(calls).wallets).toHaveLength(2));
    await waitFor(() => expect(walletAndTransactions(calls).transactions).toHaveLength(2));
    window.removeEventListener("casino:balance-changed", balanceChanged);
  });

  it("withdraws play-money and updates balance, history, and the success banner", async () => {
    const user = userEvent.setup();
    let balance = 100;
    let historyItems: WalletTransactionResponse[] = [];
    let resolvePost: (response: Response) => void = () => undefined;
    const pendingPost = new Promise<Response>((resolve) => {
      resolvePost = resolve;
    });
    const calls = stubWalletFetch((url, init) => {
      const method = init?.method ?? "GET";
      if (url === "/v1/wallets/me" && method === "GET") return json(walletOf(balance));
      if (url.startsWith("/v1/wallets/me/transactions")) return json(pageOf(historyItems));
      if (url === "/v1/wallets/me/withdrawals" && method === "POST") return pendingPost;
      return undefined;
    });

    renderWallet();
    await within(balanceSection()).findByText("100.00 PLAY");

    const withdraw = withdrawSection();
    const input = within(withdraw).getByLabelText("Amount (PLAY)");
    await user.type(input, "60.00");
    await user.click(within(withdraw).getByRole("button", { name: "Withdraw Play-Money" }));
    const processing = await within(withdraw).findByRole("button", { name: "Processing..." });
    expect(processing).toBeDisabled();

    const posts = calls.filter((call) => call.url === "/v1/wallets/me/withdrawals");
    expect(posts).toHaveLength(1);
    expect(posts[0].body).toEqual({ amount: 60 });
    expect(posts[0].headers["Idempotency-Key"]).toMatch(UUID_V4);

    const applied = txOf({
      transactionId: "t-withdrawal",
      type: "WITHDRAWAL",
      amount: 60,
      balanceAfter: 40,
      createdAt: "2026-12-12T09:05:00Z",
    });
    balance = 40;
    historyItems = [applied];
    resolvePost(json(applied));

    expect(
      await within(withdraw).findByText(
        "Withdrawal of 60.00 PLAY applied. Balance is now 40.00 PLAY.",
      ),
    ).toBeInTheDocument();
    expect(await within(balanceSection()).findByText("40.00 PLAY")).toBeInTheDocument();
    const table = await within(historySection()).findByRole("table", {
      name: "Transaction history",
    });
    expect(within(table).getByText("WITHDRAWAL")).toHaveClass("badge-danger");
    expect(within(table).getByText("60.00 PLAY")).toBeInTheDocument();
    expect(within(table).getByText("40.00 PLAY")).toBeInTheDocument();
  });

  it("maps 422 INSUFFICIENT_FUNDS to banner and inline copy, focuses amount, and resets the key", async () => {
    const user = userEvent.setup();
    let postCount = 0;
    const calls = stubWalletFetch(
      baseHandler({
        wallet: () => json(walletOf(40)),
        withdraw: () => {
          postCount += 1;
          return problem(422, "INSUFFICIENT_FUNDS");
        },
      }),
    );

    renderWallet();
    await within(balanceSection()).findByText("40.00 PLAY");
    const withdraw = withdrawSection();
    const input = within(withdraw).getByLabelText("Amount (PLAY)");
    await user.type(input, "50.00");
    await user.click(within(withdraw).getByRole("button", { name: "Withdraw Play-Money" }));

    const alert = await within(withdraw).findByRole("alert");
    expect(alert).toHaveTextContent("Insufficient play-money balance for this withdrawal.");
    expect(alert).not.toHaveTextContent(/internal detail/);
    expect(
      within(withdraw).getByText("Insufficient play-money balance for this withdrawal.", {
        selector: ".field-error",
      }),
    ).toBeInTheDocument();
    expect(input).toHaveAttribute("aria-invalid", "true");
    expect(input).toHaveFocus();

    await user.click(within(withdraw).getByRole("button", { name: "Withdraw Play-Money" }));
    await waitFor(() => expect(postCount).toBe(2));
    const posts = calls.filter((call) => call.url === "/v1/wallets/me/withdrawals");
    expect(posts[1].headers["Idempotency-Key"]).not.toBe(posts[0].headers["Idempotency-Key"]);
  });

  it("maps 400 VALIDATION_ERROR safely, focuses amount, and resets the key", async () => {
    const user = userEvent.setup();
    let postCount = 0;
    const calls = stubWalletFetch(
      baseHandler({
        wallet: () => json(walletOf(100)),
        deposit: () => {
          postCount += 1;
          return postCount === 1
            ? problem(400, "VALIDATION_ERROR", {
                fieldErrors: [{ field: "amount", message: "secret internal message" }],
              })
            : problem(400, "VALIDATION_ERROR", {
                fieldErrors: [{ field: "other", message: "secret internal message" }],
              });
        },
      }),
    );

    renderWallet();
    await within(balanceSection()).findByText("100.00 PLAY");
    const deposit = depositSection();
    const input = within(deposit).getByLabelText("Amount (PLAY)");
    await user.type(input, "25.00");
    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));

    const alert = await within(deposit).findByRole("alert");
    expect(alert).toHaveTextContent("Please correct the highlighted fields and try again.");
    expect(alert).not.toHaveTextContent(/secret|internal detail/);
    expect(
      within(deposit).getByText(
        "Enter an amount between 1.00 and 10,000.00 PLAY with up to 2 decimal places.",
      ),
    ).toBeInTheDocument();
    expect(input).toHaveAttribute("aria-invalid", "true");
    expect(input).toHaveFocus();

    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));
    await waitFor(() => expect(postCount).toBe(2));
    await waitFor(() =>
      expect(within(deposit).getByRole("alert")).toHaveTextContent(
        "Please correct the highlighted fields and try again.",
      ),
    );
    expect(
      within(deposit).queryByText(
        "Enter an amount between 1.00 and 10,000.00 PLAY with up to 2 decimal places.",
      ),
    ).not.toBeInTheDocument();
    const posts = calls.filter((call) => call.url === "/v1/wallets/me/deposits");
    expect(posts[1].headers["Idempotency-Key"]).not.toBe(posts[0].headers["Idempotency-Key"]);
  });

  it("maps 409 IDEMPOTENCY_KEY_CONFLICT to the conflict guidance and resets the key", async () => {
    const user = userEvent.setup();
    let postCount = 0;
    const calls = stubWalletFetch(
      baseHandler({
        wallet: () => json(walletOf(100)),
        deposit: () => {
          postCount += 1;
          return problem(409, "IDEMPOTENCY_KEY_CONFLICT");
        },
      }),
    );

    renderWallet();
    await within(balanceSection()).findByText("100.00 PLAY");
    const deposit = depositSection();
    await user.type(within(deposit).getByLabelText("Amount (PLAY)"), "25.00");
    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));

    const alert = await within(deposit).findByRole("alert");
    expect(alert).toHaveTextContent(
      "This request conflicted with an earlier transaction key. Please review your recent transactions before submitting a new request.",
    );
    expect(within(deposit).queryByRole("button", { name: "Retry" })).not.toBeInTheDocument();

    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));
    await waitFor(() => expect(postCount).toBe(2));
    await waitFor(() =>
      expect(within(deposit).getByRole("alert")).toHaveTextContent(
        "This request conflicted with an earlier transaction key.",
      ),
    );
    const posts = calls.filter((call) => call.url === "/v1/wallets/me/deposits");
    expect(posts[1].headers["Idempotency-Key"]).not.toBe(posts[0].headers["Idempotency-Key"]);
  });

  it("reuses the exact Idempotency-Key across network/503 retries and resets it after success", async () => {
    const user = userEvent.setup();
    let postCount = 0;
    let balance = 100;
    let historyItems: WalletTransactionResponse[] = [];
    const calls = stubWalletFetch((url, init) => {
      const method = init?.method ?? "GET";
      if (url === "/v1/wallets/me" && method === "GET") return json(walletOf(balance));
      if (url.startsWith("/v1/wallets/me/transactions")) return json(pageOf(historyItems));
      if (url === "/v1/wallets/me/deposits" && method === "POST") {
        postCount += 1;
        if (postCount === 1) return Promise.reject(new TypeError("offline"));
        if (postCount === 2) return problem(503, "SERVICE_UNAVAILABLE");
        const amount = (JSON.parse(String(init?.body ?? "{}")) as { amount: number }).amount;
        balance += amount;
        historyItems = [
          txOf({
            transactionId: `t-${postCount}`,
            amount,
            balanceAfter: balance,
            createdAt: `2026-12-11T10:3${postCount}:00Z`,
          }),
        ];
        return json(historyItems[0]);
      }
      return undefined;
    });

    renderWallet();
    await within(balanceSection()).findByText("100.00 PLAY");
    const deposit = depositSection();
    await user.type(within(deposit).getByLabelText("Amount (PLAY)"), "10.00");
    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));

    const firstAlert = await within(deposit).findByRole("alert");
    expect(firstAlert).toHaveTextContent(
      "We couldn’t complete your deposit right now. Please try again shortly.",
    );
    expect(firstAlert).not.toHaveTextContent(/offline|internal detail/);
    await user.click(within(deposit).getByRole("button", { name: "Retry" }));
    await waitFor(() => expect(postCount).toBe(2));
    expect(await within(deposit).findByRole("alert")).toHaveTextContent(
      "We couldn’t complete your deposit right now.",
    );
    await user.click(within(deposit).getByRole("button", { name: "Retry" }));
    await waitFor(() => expect(postCount).toBe(3));

    expect(
      await within(deposit).findByText(
        "Deposit of 10.00 PLAY applied. Balance is now 110.00 PLAY.",
      ),
    ).toBeInTheDocument();
    const posts = calls.filter((call) => call.url === "/v1/wallets/me/deposits");
    expect(posts).toHaveLength(3);
    expect(new Set(posts.map((call) => call.headers["Idempotency-Key"])).size).toBe(1);

    await user.type(within(deposit).getByLabelText("Amount (PLAY)"), "15.00");
    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));
    expect(
      await within(deposit).findByText(
        "Deposit of 15.00 PLAY applied. Balance is now 125.00 PLAY.",
      ),
    ).toBeInTheDocument();
    const allPosts = calls.filter((call) => call.url === "/v1/wallets/me/deposits");
    expect(allPosts).toHaveLength(4);
    expect(allPosts[3].headers["Idempotency-Key"]).not.toBe(allPosts[0].headers["Idempotency-Key"]);
  });

  it("resets the idempotency key and clears the retry banner when the amount changes after a failure", async () => {
    const user = userEvent.setup();
    let postCount = 0;
    const calls = stubWalletFetch(
      baseHandler({
        wallet: () => json(walletOf(250)),
        deposit: () => {
          postCount += 1;
          if (postCount === 1) return problem(503, "SERVICE_UNAVAILABLE");
          return json(txOf({ amount: 20, balanceAfter: 270 }));
        },
      }),
    );

    renderWallet();
    await within(balanceSection()).findByText("250.00 PLAY");
    const deposit = depositSection();
    const input = within(deposit).getByLabelText("Amount (PLAY)");
    await user.type(input, "10.00");
    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));
    expect(await within(deposit).findByRole("alert")).toHaveTextContent(
      "We couldn’t complete your deposit right now.",
    );
    expect(within(deposit).getByRole("button", { name: "Retry" })).toBeInTheDocument();

    await user.clear(input);
    await user.type(input, "20.00");
    expect(within(deposit).queryByRole("alert")).not.toBeInTheDocument();
    expect(within(deposit).queryByRole("button", { name: "Retry" })).not.toBeInTheDocument();

    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));
    expect(
      await within(deposit).findByText(
        "Deposit of 20.00 PLAY applied. Balance is now 270.00 PLAY.",
      ),
    ).toBeInTheDocument();
    const posts = calls.filter((call) => call.url === "/v1/wallets/me/deposits");
    expect(posts).toHaveLength(2);
    expect(posts[1].headers["Idempotency-Key"]).not.toBe(posts[0].headers["Idempotency-Key"]);
  });

  it("honours 429 Retry-After with a disabled submit, live countdown, then reuses the key", async () => {
    const user = userEvent.setup();
    let postCount = 0;
    const calls = stubWalletFetch(
      baseHandler({
        wallet: () => json(walletOf(100)),
        deposit: () => {
          postCount += 1;
          return postCount === 1
            ? problem(429, "RATE_LIMIT_EXCEEDED", {}, { "Retry-After": "1" })
            : json(txOf({ amount: 10, balanceAfter: 110 }));
        },
      }),
    );

    renderWallet();
    await within(balanceSection()).findByText("100.00 PLAY");
    const deposit = depositSection();
    await user.type(within(deposit).getByLabelText("Amount (PLAY)"), "10.00");
    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));

    expect(await within(deposit).findByRole("alert")).toHaveTextContent(
      "Too many requests. Please wait 1 second before trying again.",
    );
    const submit = within(deposit).getByRole("button", { name: "Deposit Play-Money" });
    expect(submit).toBeDisabled();
    expect(within(deposit).queryByRole("button", { name: "Retry" })).not.toBeInTheDocument();
    await waitFor(() => expect(submit).not.toBeDisabled(), { timeout: 2500 });
    expect(within(deposit).getByRole("alert")).toHaveTextContent(
      "Too many requests. Please wait a moment before trying again.",
    );

    await user.click(submit);
    await waitFor(() => expect(postCount).toBe(2));
    const posts = calls.filter((call) => call.url === "/v1/wallets/me/deposits");
    expect(posts[1].headers["Idempotency-Key"]).toBe(posts[0].headers["Idempotency-Key"]);
    expect(
      await within(deposit).findByText(
        "Deposit of 10.00 PLAY applied. Balance is now 110.00 PLAY.",
      ),
    ).toBeInTheDocument();
  });

  it("falls back gracefully on 429 without Retry-After", async () => {
    const user = userEvent.setup();
    stubWalletFetch(
      baseHandler({
        wallet: () => json(walletOf(100)),
        deposit: () => problem(429, "RATE_LIMIT_EXCEEDED"),
      }),
    );

    renderWallet();
    await within(balanceSection()).findByText("100.00 PLAY");
    const deposit = depositSection();
    await user.type(within(deposit).getByLabelText("Amount (PLAY)"), "10.00");
    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));
    expect(await within(deposit).findByRole("alert")).toHaveTextContent(
      "Too many requests. Please wait a moment before trying again.",
    );
    expect(within(deposit).getByRole("button", { name: "Deposit Play-Money" })).toBeEnabled();
  });

  it("renders newest-first history rows, applies/clears filters, and validates date range inline", async () => {
    const user = userEvent.setup();
    const depositTx = txOf({
      transactionId: "t-deposit",
      type: "DEPOSIT",
      amount: 250,
      balanceAfter: 250,
      createdAt: "2026-12-11T10:20:00Z",
    });
    const withdrawalTx = txOf({
      transactionId: "t-withdrawal",
      type: "WITHDRAWAL",
      amount: 60,
      balanceAfter: 190,
      createdAt: "2026-12-12T09:05:00Z",
    });
    const calls = stubWalletFetch(
      baseHandler({
        wallet: () => json(walletOf(190)),
        transactions: (url) =>
          url.includes("type=DEPOSIT")
            ? json(pageOf([depositTx]))
            : json(pageOf([withdrawalTx, depositTx], { totalItems: 2, totalPages: 1 })),
      }),
    );

    renderWallet();
    const initialTable = await within(historySection()).findByRole("table", {
      name: "Transaction history",
    });
    for (const header of ["Date (UTC)", "Type", "Amount", "Balance After"]) {
      expect(within(initialTable).getByRole("columnheader", { name: header })).toBeInTheDocument();
    }
    const initialRows = within(initialTable.querySelector("tbody") as HTMLElement).getAllByRole(
      "row",
    );
    expect(initialRows[0]).toHaveTextContent("WITHDRAWAL");
    expect(initialRows[0]).toHaveTextContent("12 Dec 2026, 09:05 UTC");
    expect(initialRows[1]).toHaveTextContent("DEPOSIT");
    expect(within(initialTable).getByText("WITHDRAWAL")).toHaveClass("badge-danger");
    expect(within(initialTable).getByText("DEPOSIT")).toHaveClass("badge-success");
    expect(walletAndTransactions(calls).transactions[0].url).toBe(
      "/v1/wallets/me/transactions?page=0&pageSize=20",
    );

    const history = historySection();
    await user.selectOptions(within(history).getByLabelText("Type"), "DEPOSIT");
    fireEvent.change(within(history).getByLabelText("From (UTC)"), {
      target: { value: "2026-12-01T00:00" },
    });
    fireEvent.change(within(history).getByLabelText("To (UTC)"), {
      target: { value: "2026-12-31T23:59" },
    });
    await user.click(within(history).getByRole("button", { name: "Apply Filters" }));
    await waitFor(() => expect(walletAndTransactions(calls).transactions).toHaveLength(2));
    const filterUrl = new URL(walletAndTransactions(calls).transactions[1].url, "http://localhost");
    expect(filterUrl.searchParams.get("type")).toBe("DEPOSIT");
    expect(filterUrl.searchParams.get("from")).toBe("2026-12-01T00:00:00Z");
    expect(filterUrl.searchParams.get("to")).toBe("2026-12-31T23:59:00Z");
    expect(filterUrl.searchParams.get("page")).toBe("0");
    expect(filterUrl.searchParams.get("pageSize")).toBe("20");
    const filteredTable = await within(historySection()).findByRole("table", {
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
    const filterAlert = await within(historySection()).findByRole("alert");
    expect(filterAlert).toHaveTextContent("Start date must be on or before end date.");
    expect(screen.getByLabelText("From (UTC)")).toHaveAttribute("aria-invalid", "true");
    expect(screen.getByLabelText("To (UTC)")).toHaveAttribute("aria-invalid", "true");
    expect(screen.getByLabelText("From (UTC)")).toHaveAttribute(
      "aria-describedby",
      "wallet-filter-error",
    );
    await waitFor(() => expect(filterAlert).toHaveFocus());
    expect(walletAndTransactions(calls).transactions).toHaveLength(2);

    fireEvent.change(screen.getByLabelText("To (UTC)"), {
      target: { value: "2026-12-31T23:59" },
    });
    expect(within(historySection()).queryByRole("alert")).not.toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Clear Filters" }));
    await waitFor(() => expect(walletAndTransactions(calls).transactions).toHaveLength(3));
    const clearedUrl = new URL(
      walletAndTransactions(calls).transactions[2].url,
      "http://localhost",
    );
    expect(clearedUrl.searchParams.get("type")).toBeNull();
    expect(clearedUrl.searchParams.get("from")).toBeNull();
    expect(clearedUrl.searchParams.get("to")).toBeNull();
    expect(clearedUrl.searchParams.get("page")).toBe("0");
    expect(screen.getByLabelText("Type")).toHaveValue("");
    expect(screen.getByLabelText("From (UTC)")).toHaveValue("");
    expect(screen.getByLabelText("To (UTC)")).toHaveValue("");
    expect(
      await within(historySection()).findByRole("table", { name: "Transaction history" }),
    ).toBeInTheDocument();
  });

  it("maps server INVALID_DATE_RANGE to the inline filter error with role alert", async () => {
    const user = userEvent.setup();
    let transactionCalls = 0;
    stubWalletFetch(
      baseHandler({
        wallet: () => json(walletOf(250)),
        transactions: () => {
          transactionCalls += 1;
          return transactionCalls === 1
            ? json(pageOf([txOf()]))
            : problem(400, "INVALID_DATE_RANGE");
        },
      }),
    );

    renderWallet();
    await within(historySection()).findByRole("table", { name: "Transaction history" });
    await user.selectOptions(within(historySection()).getByLabelText("Type"), "WITHDRAWAL");
    await user.click(within(historySection()).getByRole("button", { name: "Apply Filters" }));

    const alert = await within(historySection()).findByRole("alert");
    expect(alert).toHaveTextContent("Start date must be on or before end date.");
    expect(alert).not.toHaveTextContent(/internal detail/);
    await waitFor(() => expect(alert).toHaveFocus());
    expect(within(historySection()).queryByRole("table")).not.toBeInTheDocument();
    expect(screen.getByLabelText("From (UTC)")).toHaveAttribute("aria-invalid", "true");
  });

  it("paginates transaction history with disabled boundaries and a polite page announcement", async () => {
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
    const calls = stubWalletFetch(
      baseHandler({
        wallet: () => json(walletOf(40)),
        transactions: (url) => {
          const page = new URL(url, "http://localhost").searchParams.get("page");
          return page === "1"
            ? json(pageOf(secondPage, { page: 1, totalItems: 25, totalPages: 2 }))
            : json(pageOf(firstPage, { page: 0, totalItems: 25, totalPages: 2 }));
        },
      }),
    );

    renderWallet();
    const initialTable = await within(historySection()).findByRole("table", {
      name: "Transaction history",
    });
    const rows = within(initialTable.querySelector("tbody") as HTMLElement).getAllByRole("row");
    expect(rows).toHaveLength(2);
    expect(rows[0]).toHaveTextContent("WITHDRAWAL");
    expect(rows[1]).toHaveTextContent("DEPOSIT");

    const nav = within(historySection()).getByRole("navigation", {
      name: "Transaction history pagination",
    });
    const pageText = within(nav).getByText("Page 1 of 2 (25 total)");
    expect(pageText).toHaveAttribute("aria-live", "polite");
    expect(within(nav).getByRole("button", { name: "Previous" })).toBeDisabled();
    expect(within(nav).getByRole("button", { name: "Next" })).toBeEnabled();

    await user.click(within(nav).getByRole("button", { name: "Next" }));
    await waitFor(() => expect(walletAndTransactions(calls).transactions).toHaveLength(2));
    expect(walletAndTransactions(calls).transactions[1].url).toContain("page=1");
    const secondNav = await within(historySection()).findByRole("navigation", {
      name: "Transaction history pagination",
    });
    expect(within(secondNav).getByText("Page 2 of 2 (25 total)")).toHaveAttribute(
      "aria-live",
      "polite",
    );
    expect(within(secondNav).getByRole("button", { name: "Previous" })).toBeEnabled();
    expect(within(secondNav).getByRole("button", { name: "Next" })).toBeDisabled();
    const secondTable = within(historySection()).getByRole("table", {
      name: "Transaction history",
    });
    expect(within(secondTable).getByText("5.00 PLAY")).toBeInTheDocument();
    expect(within(secondTable).queryByText("10.00 PLAY")).not.toBeInTheDocument();
  });

  it("shows the new-account empty state whose action focuses the Deposit amount input", async () => {
    const user = userEvent.setup();
    stubWalletFetch(
      baseHandler({ wallet: () => json(walletOf(0)), transactions: () => json(pageOf([])) }),
    );

    renderWallet();
    expect(await within(balanceSection()).findByText("0.00 PLAY")).toBeInTheDocument();
    const emptyHeading = await within(historySection()).findByRole("heading", {
      level: 3,
      name: "No transactions yet. Make a simulated play-money deposit to get started.",
    });
    expect(emptyHeading).toBeInTheDocument();
    expect(
      within(historySection()).queryByRole("navigation", {
        name: "Transaction history pagination",
      }),
    ).not.toBeInTheDocument();

    await user.click(within(historySection()).getByRole("button", { name: "Make a Deposit" }));
    expect(within(depositSection()).getByLabelText("Amount (PLAY)")).toHaveFocus();
  });

  it("shows the filtered empty state and its Clear Filters action resets the query", async () => {
    const user = userEvent.setup();
    const calls = stubWalletFetch(
      baseHandler({
        wallet: () => json(walletOf(250)),
        transactions: (url) =>
          url.includes("type=WITHDRAWAL")
            ? json(pageOf([]))
            : json(pageOf([txOf({ transactionId: "t-deposit" })])),
      }),
    );

    renderWallet();
    await within(historySection()).findByRole("table", { name: "Transaction history" });
    await user.selectOptions(within(historySection()).getByLabelText("Type"), "WITHDRAWAL");
    await user.click(within(historySection()).getByRole("button", { name: "Apply Filters" }));

    const emptyHeading = await within(historySection()).findByRole("heading", {
      level: 3,
      name: "No transactions match your filters.",
    });
    expect(emptyHeading).toBeInTheDocument();
    const emptySection = emptyHeading.closest("section") as HTMLElement;
    await user.click(within(emptySection).getByRole("button", { name: "Clear Filters" }));
    await waitFor(() => expect(walletAndTransactions(calls).transactions).toHaveLength(3));
    const lastUrl = new URL(walletAndTransactions(calls).transactions[2].url, "http://localhost");
    expect(lastUrl.searchParams.get("type")).toBeNull();
    expect(lastUrl.searchParams.get("page")).toBe("0");
    expect(screen.getByLabelText("Type")).toHaveValue("");
    expect(
      await within(historySection()).findByRole("table", { name: "Transaction history" }),
    ).toBeInTheDocument();
  });

  it("shows a history error with Retry disabled while refetching, then recovers", async () => {
    const user = userEvent.setup();
    let transactionCalls = 0;
    let resolveRetry: (response: Response) => void = () => undefined;
    const retryResponse = new Promise<Response>((resolve) => {
      resolveRetry = resolve;
    });
    const calls = stubWalletFetch(
      baseHandler({
        wallet: () => json(walletOf(250)),
        transactions: () => {
          transactionCalls += 1;
          return transactionCalls === 1 ? problem(503, "SERVICE_UNAVAILABLE") : retryResponse;
        },
      }),
    );

    renderWallet();
    const alert = await within(historySection()).findByRole("alert");
    expect(alert).toHaveTextContent("We couldn’t load your transaction history right now.");
    expect(alert).not.toHaveTextContent(/internal detail/);
    await user.click(within(historySection()).getByRole("button", { name: "Retry" }));
    await waitFor(() =>
      expect(within(historySection()).getByRole("button", { name: "Retry" })).toBeDisabled(),
    );
    expect(within(historySection()).getByRole("button", { name: "Retry" })).toHaveAttribute(
      "aria-busy",
      "true",
    );
    expect(within(historySection()).getByRole("alert")).toHaveTextContent(
      "We couldn’t load your transaction history right now.",
    );

    resolveRetry(json(pageOf([txOf({ transactionId: "t-after-retry" })])));
    const table = await within(historySection()).findByRole("table", {
      name: "Transaction history",
    });
    expect(within(table).getByText("DEPOSIT")).toBeInTheDocument();
    expect(within(historySection()).queryByRole("alert")).not.toBeInTheDocument();
    expect(walletAndTransactions(calls).transactions).toHaveLength(2);
  });

  it("treats a malformed transaction history body as a load error", async () => {
    stubWalletFetch(
      baseHandler({
        wallet: () => json(walletOf(250)),
        transactions: () => json({ items: "not-an-array" }),
      }),
    );

    renderWallet();

    expect(await within(historySection()).findByRole("alert")).toHaveTextContent(
      "We couldn’t load your transaction history right now.",
    );
    expect(within(historySection()).queryByRole("table")).not.toBeInTheDocument();
  });

  it("clears the session and redirects to responsible gambling on a 403 exclusion", async () => {
    stubWalletFetch((url) => {
      if (url === "/v1/wallets/me" || url.startsWith("/v1/wallets/me/transactions"))
        return problem(403, "SELF_EXCLUDED");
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

  it("clears the session and redirects when a deposit receives 403 SELF_EXCLUDED", async () => {
    const user = userEvent.setup();
    stubWalletFetch(
      baseHandler({
        wallet: () => json(walletOf(250)),
        transactions: () => json(pageOf([])),
        deposit: () => problem(403, "SELF_EXCLUDED"),
      }),
    );

    const { router } = renderRouter("/wallet");
    await screen.findByRole("heading", { level: 2, name: "Simulated Deposit" });
    const deposit = depositSection();
    await user.type(within(deposit).getByLabelText("Amount (PLAY)"), "10.00");
    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));

    await waitFor(() => expect(router.state.location.pathname).toBe("/responsible-gambling"));
    expect(await screen.findByRole("alert")).toHaveTextContent(/self-exclusion is now active/i);
    expect(getStoredSession()).toBeNull();
    expect(getExcluded()).toBe(true);
    expect(screen.queryByText(/Deposit of/)).not.toBeInTheDocument();
  });
});
