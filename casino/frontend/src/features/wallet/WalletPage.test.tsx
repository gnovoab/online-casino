import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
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

const txOf = (overrides: Record<string, unknown> = {}) => ({
  transactionId: "33333333-3333-4333-8333-333333333333",
  walletId: "11111111-1111-4111-8111-111111111111",
  type: "DEPOSIT",
  amount: 250,
  balanceAfter: 350,
  createdAt: "2026-12-11T10:20:00Z",
  ...overrides,
});

function baseHandler(
  overrides: {
    deposit?: (init?: RequestInit) => Response | Promise<Response>;
    withdraw?: (init?: RequestInit) => Response | Promise<Response>;
  } = {},
): Handler {
  return (url, init) => {
    const method = init?.method ?? "GET";
    if (url === "/v1/wallets/me/deposits" && method === "POST")
      return overrides.deposit ? overrides.deposit(init) : json(txOf());
    if (url === "/v1/wallets/me/withdrawals" && method === "POST")
      return overrides.withdraw
        ? overrides.withdraw(init)
        : json(txOf({ type: "WITHDRAWAL", amount: 60, balanceAfter: 190 }));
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

function renderWallet() {
  return render(
    <MemoryRouter>
      <AuthProvider>
        <WalletPage />
      </AuthProvider>
    </MemoryRouter>,
  );
}

const depositSection = () => screen.getByRole("region", { name: "Simulated Deposit" });
const withdrawSection = () => screen.getByRole("region", { name: "Simulated Withdrawal" });
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const postCalls = (calls: RecordedCall[], path: string) =>
  calls.filter((call) => call.url === path && call.method === "POST");

describe("WalletPage forms slice", () => {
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

  it("renders the play-money reminder and both clearly labelled forms with amount hints", async () => {
    stubWalletFetch(baseHandler());

    renderWallet();

    expect(
      await screen.findByRole("heading", { level: 1, name: "Play-Money Wallet" }),
    ).toBeInTheDocument();
    expect(
      screen.getByText("PLAY credits are for fun only and have no cash value."),
    ).toBeInTheDocument();
    for (const section of [depositSection(), withdrawSection()]) {
      const input = within(section).getByLabelText("Amount (PLAY)");
      expect(input).toHaveAttribute("inputmode", "decimal");
      expect(input).toHaveAccessibleDescription(/1\.00 to 10,000\.00 PLAY/);
    }
    expect(
      within(depositSection()).getByRole("button", { name: "Deposit Play-Money" }),
    ).toBeEnabled();
    expect(
      within(withdrawSection()).getByRole("button", { name: "Withdraw Play-Money" }),
    ).toBeEnabled();
  });

  it("validates deposit amounts client-side without sending a request and focuses the amount input", async () => {
    const user = userEvent.setup();
    const calls = stubWalletFetch(baseHandler());

    renderWallet();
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
    expect(calls.filter((call) => call.method === "POST")).toHaveLength(0);
  });

  it("deposits with a UUID v4 Idempotency-Key, guards double-submit, and dispatches balance-changed", async () => {
    const user = userEvent.setup();
    let resolvePost: (response: Response) => void = () => undefined;
    const pendingPost = new Promise<Response>((resolve) => {
      resolvePost = resolve;
    });
    const calls = stubWalletFetch(baseHandler({ deposit: () => pendingPost }));
    const balanceChanged = vi.fn();
    window.addEventListener("casino:balance-changed", balanceChanged);

    renderWallet();
    const deposit = depositSection();
    const input = within(deposit).getByLabelText("Amount (PLAY)");
    await user.type(input, "250.00");
    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));

    const processing = await within(deposit).findByRole("button", { name: "Processing..." });
    expect(processing).toBeDisabled();
    expect(processing).toHaveAttribute("aria-busy", "true");
    expect(input).toBeDisabled();
    fireEvent.submit(processing.closest("form") as HTMLFormElement);

    const posts = postCalls(calls, "/v1/wallets/me/deposits");
    expect(posts).toHaveLength(1);
    expect(posts[0].body).toEqual({ amount: 250 });
    expect(posts[0].headers["Idempotency-Key"]).toMatch(UUID_V4);
    expect(posts[0].headers.Authorization).toBe("Bearer jwt-wallet");

    resolvePost(json(txOf()));
    expect(
      await within(deposit).findByText(
        "Deposit of 250.00 PLAY applied. Balance is now 350.00 PLAY.",
      ),
    ).toBeInTheDocument();
    expect(within(deposit).getByRole("status")).toHaveTextContent(
      "Deposit of 250.00 PLAY applied. Balance is now 350.00 PLAY.",
    );
    expect(input).toHaveValue("");
    expect(input).toBeEnabled();
    expect(balanceChanged).toHaveBeenCalledTimes(1);
    expect(window.localStorage.length).toBe(0);
    expect(window.sessionStorage.length).toBe(0);
    window.removeEventListener("casino:balance-changed", balanceChanged);
  });

  it("withdraws play-money and updates the success banner and balance-changed event", async () => {
    const user = userEvent.setup();
    const calls = stubWalletFetch(baseHandler());
    const balanceChanged = vi.fn();
    window.addEventListener("casino:balance-changed", balanceChanged);

    renderWallet();
    const withdraw = withdrawSection();
    const input = within(withdraw).getByLabelText("Amount (PLAY)");
    await user.type(input, "60.00");
    await user.click(within(withdraw).getByRole("button", { name: "Withdraw Play-Money" }));

    expect(
      await within(withdraw).findByText(
        "Withdrawal of 60.00 PLAY applied. Balance is now 190.00 PLAY.",
      ),
    ).toBeInTheDocument();
    const posts = postCalls(calls, "/v1/wallets/me/withdrawals");
    expect(posts).toHaveLength(1);
    expect(posts[0].body).toEqual({ amount: 60 });
    expect(posts[0].headers["Idempotency-Key"]).toMatch(UUID_V4);
    expect(balanceChanged).toHaveBeenCalledTimes(1);
    window.removeEventListener("casino:balance-changed", balanceChanged);
  });

  it("maps 422 INSUFFICIENT_FUNDS to banner and inline copy, focuses amount, and resets the key", async () => {
    const user = userEvent.setup();
    let postCount = 0;
    const calls = stubWalletFetch(
      baseHandler({
        withdraw: () => {
          postCount += 1;
          return problem(422, "INSUFFICIENT_FUNDS");
        },
      }),
    );

    renderWallet();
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
    await waitFor(() =>
      expect(within(withdraw).getByRole("alert")).toHaveTextContent(
        "Insufficient play-money balance for this withdrawal.",
      ),
    );
    const posts = postCalls(calls, "/v1/wallets/me/withdrawals");
    expect(posts[1].headers["Idempotency-Key"]).not.toBe(posts[0].headers["Idempotency-Key"]);
  });

  it("maps 400 VALIDATION_ERROR safely, focuses amount, and resets the key", async () => {
    const user = userEvent.setup();
    let postCount = 0;
    const calls = stubWalletFetch(
      baseHandler({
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
    const posts = postCalls(calls, "/v1/wallets/me/deposits");
    expect(posts[1].headers["Idempotency-Key"]).not.toBe(posts[0].headers["Idempotency-Key"]);
  });

  it("maps 409 IDEMPOTENCY_KEY_CONFLICT to the conflict guidance and resets the key", async () => {
    const user = userEvent.setup();
    let postCount = 0;
    const calls = stubWalletFetch(
      baseHandler({
        deposit: () => {
          postCount += 1;
          return problem(409, "IDEMPOTENCY_KEY_CONFLICT");
        },
      }),
    );

    renderWallet();
    const deposit = depositSection();
    await user.type(within(deposit).getByLabelText("Amount (PLAY)"), "25.00");
    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));

    expect(await within(deposit).findByRole("alert")).toHaveTextContent(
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
    const posts = postCalls(calls, "/v1/wallets/me/deposits");
    expect(posts[1].headers["Idempotency-Key"]).not.toBe(posts[0].headers["Idempotency-Key"]);
  });

  it("reuses the exact Idempotency-Key across network/503 retries and resets it after success", async () => {
    const user = userEvent.setup();
    let postCount = 0;
    const calls = stubWalletFetch(
      baseHandler({
        deposit: (init) => {
          postCount += 1;
          if (postCount === 1) return Promise.reject(new TypeError("offline"));
          if (postCount === 2) return problem(503, "SERVICE_UNAVAILABLE");
          const amount = (JSON.parse(String(init?.body ?? "{}")) as { amount: number }).amount;
          return json(txOf({ amount, balanceAfter: amount + 100 }));
        },
      }),
    );

    renderWallet();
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

    const posts = postCalls(calls, "/v1/wallets/me/deposits");
    expect(posts).toHaveLength(3);
    expect(new Set(posts.map((call) => call.headers["Idempotency-Key"])).size).toBe(1);

    await user.type(within(deposit).getByLabelText("Amount (PLAY)"), "15.00");
    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));
    expect(
      await within(deposit).findByText(
        "Deposit of 15.00 PLAY applied. Balance is now 115.00 PLAY.",
      ),
    ).toBeInTheDocument();
    const allPosts = postCalls(calls, "/v1/wallets/me/deposits");
    expect(allPosts).toHaveLength(4);
    expect(allPosts[3].headers["Idempotency-Key"]).not.toBe(allPosts[0].headers["Idempotency-Key"]);
  });

  it("resets the idempotency key and clears the retry banner when the amount changes after a failure", async () => {
    const user = userEvent.setup();
    let postCount = 0;
    const calls = stubWalletFetch(
      baseHandler({
        deposit: () => {
          postCount += 1;
          if (postCount === 1) return problem(503, "SERVICE_UNAVAILABLE");
          return json(txOf({ amount: 20, balanceAfter: 270 }));
        },
      }),
    );

    renderWallet();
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
    const posts = postCalls(calls, "/v1/wallets/me/deposits");
    expect(posts).toHaveLength(2);
    expect(posts[1].headers["Idempotency-Key"]).not.toBe(posts[0].headers["Idempotency-Key"]);
  });

  it("honours 429 Retry-After with a disabled submit, live countdown, then reuses the key", async () => {
    const user = userEvent.setup();
    let postCount = 0;
    const calls = stubWalletFetch(
      baseHandler({
        deposit: () => {
          postCount += 1;
          return postCount === 1
            ? problem(429, "RATE_LIMIT_EXCEEDED", {}, { "Retry-After": "1" })
            : json(txOf({ amount: 10, balanceAfter: 110 }));
        },
      }),
    );

    renderWallet();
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
    const posts = postCalls(calls, "/v1/wallets/me/deposits");
    expect(posts[1].headers["Idempotency-Key"]).toBe(posts[0].headers["Idempotency-Key"]);
    expect(
      await within(deposit).findByText(
        "Deposit of 10.00 PLAY applied. Balance is now 110.00 PLAY.",
      ),
    ).toBeInTheDocument();
  });

  it("falls back gracefully on 429 without Retry-After", async () => {
    const user = userEvent.setup();
    stubWalletFetch(baseHandler({ deposit: () => problem(429, "RATE_LIMIT_EXCEEDED") }));

    renderWallet();
    const deposit = depositSection();
    await user.type(within(deposit).getByLabelText("Amount (PLAY)"), "10.00");
    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));
    expect(await within(deposit).findByRole("alert")).toHaveTextContent(
      "Too many requests. Please wait a moment before trying again.",
    );
    expect(within(deposit).getByRole("button", { name: "Deposit Play-Money" })).toBeEnabled();
  });

  it("clears the session and redirects when a deposit receives 403 SELF_EXCLUDED", async () => {
    const user = userEvent.setup();
    stubWalletFetch((url, init) => {
      if (url === "/v1/wallets/me/deposits" && (init?.method ?? "GET") === "POST")
        return problem(403, "SELF_EXCLUDED");
      return undefined;
    });

    const { router } = renderRouter("/wallet");
    await screen.findByRole("heading", { level: 2, name: "Simulated Deposit" });
    const deposit = depositSection();
    await user.type(within(deposit).getByLabelText("Amount (PLAY)"), "10.00");
    await user.click(within(deposit).getByRole("button", { name: "Deposit Play-Money" }));

    await waitFor(() => expect(router.state.location.pathname).toBe("/responsible-gambling"));
    expect(await screen.findByRole("alert")).toHaveTextContent(/self-exclusion is now active/i);
    expect(getStoredSession()).toBeNull();
    expect(getExcluded()).toBe(true);
    expect(window.localStorage.length).toBe(0);
    expect(window.sessionStorage.length).toBe(0);
    expect(screen.queryByText(/Deposit of/)).not.toBeInTheDocument();
  });
});
