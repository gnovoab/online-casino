import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { AuthProvider } from "../../auth/AuthProvider";
import { setStoredSession } from "../../auth/sessionStore";
import { WalletPage } from "./WalletPage";

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });

const problem = (status: number, errorCode: string) =>
  json({ type: "about:blank", title: "Error", status, detail: "internal", errorCode }, status);

const applied = (amount: number, balanceAfter: number) =>
  json({
    transactionId: "33333333-3333-4333-8333-333333333333",
    walletId: "11111111-1111-4111-8111-111111111111",
    type: "WITHDRAWAL",
    amount,
    balanceAfter,
    createdAt: "2026-12-11T10:20:00Z",
  });

/** Fake wallet server: `server.balance` is what every balance read returns. */
function stubServer(withdraw: (server: { balance: number }) => Response | Promise<Response>) {
  const server = { balance: 100 };
  const keys: string[] = [];
  const bodies: unknown[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn((url: string, init?: RequestInit) => {
      if (url === "/v1/wallets/me/withdrawals" && init?.method === "POST") {
        keys.push((init.headers as Record<string, string>)["Idempotency-Key"]);
        bodies.push(JSON.parse(String(init.body)));
        return Promise.resolve(withdraw(server));
      }
      if (url.startsWith("/v1/wallets/me/transactions"))
        return Promise.resolve(json({ items: [], page: 0, totalPages: 0, totalItems: 0 }));
      if (url !== "/v1/wallets/me") return Promise.resolve(problem(401, "UNAUTHORIZED"));
      return Promise.resolve(
        json({
          walletId: "11111111-1111-4111-8111-111111111111",
          playerId: "22222222-2222-4222-8222-222222222222",
          balance: server.balance,
          currency: "PLAY",
          updatedAt: "2026-12-11T10:20:00Z",
        }),
      );
    }),
  );
  return { server, keys, bodies };
}

function renderWallet() {
  render(
    <MemoryRouter>
      <AuthProvider>
        <WalletPage />
      </AuthProvider>
    </MemoryRouter>,
  );
  const form = screen.getByRole("region", { name: "Simulated Withdrawal" });
  return {
    form: within(form),
    input: within(form).getByLabelText("Amount (PLAY)"),
    submit: () => within(form).getByRole("button", { name: "Withdraw Play-Money" }),
  };
}

const balanceShows = async (text: string) =>
  expect(
    await within(screen.getByRole("region", { name: "Balance Summary" })).findByText(text),
  ).toBeInTheDocument();

describe("WalletPage withdrawal form", () => {
  beforeEach(() => {
    setStoredSession({
      accessToken: "jwt-wallet",
      expiresAt: Date.now() + 900_000,
      lastLoginAt: null,
    });
  });

  afterEach(() => {
    cleanup();
    window.sessionStorage.clear();
    setStoredSession(null);
    vi.unstubAllGlobals();
  });

  it("AC-WAL-3: withdraws by keyboard, sends once on double submit, and shows success only after the server confirms", async () => {
    const user = userEvent.setup();
    let confirm: () => void = () => undefined;
    const { keys, bodies } = stubServer(
      (server) =>
        new Promise<Response>((resolve) => {
          confirm = () => {
            server.balance = 40;
            resolve(applied(60, 40));
          };
        }),
    );
    const { form, input } = renderWallet();
    await balanceShows("100.00 PLAY");

    await user.type(input, "60.00{Enter}");
    const processing = form.getByRole("button", { name: "Processing..." });
    expect(processing).toBeDisabled();
    fireEvent.submit(processing.closest("form") as HTMLFormElement);
    expect(keys).toHaveLength(1);
    expect(bodies).toEqual([{ amount: 60 }]);
    expect(form.queryByRole("status")).not.toBeInTheDocument();
    await balanceShows("100.00 PLAY");

    confirm();
    expect(await form.findByRole("status")).toHaveTextContent(
      "Withdrawal of 60.00 PLAY applied. Balance is now 40.00 PLAY.",
    );
    await balanceShows("40.00 PLAY");
    expect(input).toHaveValue("");
  });

  it("AC-WAL-3: refuses an overdraw, focuses the amount and shows the server balance", async () => {
    const user = userEvent.setup();
    const { keys } = stubServer((server) => {
      // Spent elsewhere since the page loaded.
      server.balance = 40;
      return problem(422, "INSUFFICIENT_FUNDS");
    });
    const { form, input, submit } = renderWallet();
    await balanceShows("100.00 PLAY");

    await user.type(input, "50.00");
    await user.click(submit());
    expect(await form.findByRole("alert")).toHaveTextContent(
      "Insufficient play-money balance for this withdrawal.",
    );
    expect(input).toHaveAccessibleDescription(/Insufficient play-money balance/);
    expect(input).toHaveAttribute("aria-invalid", "true");
    expect(input).toHaveFocus();
    expect(form.queryByRole("status")).not.toBeInTheDocument();
    await balanceShows("40.00 PLAY");

    await user.click(submit());
    await waitFor(() => expect(keys).toHaveLength(2));
    expect(keys[1]).not.toBe(keys[0]);
  });

  it("AC-WAL-5: rejects out-of-bounds and over-precise amounts without sending", async () => {
    const user = userEvent.setup();
    const { keys } = stubServer(() => applied(1, 99));
    const { input, submit } = renderWallet();

    for (const raw of ["10.999", "0.00", "-5.00", "10000.01"]) {
      await user.clear(input);
      await user.type(input, raw);
      await user.click(submit());
      expect(input).toHaveAttribute("aria-invalid", "true");
    }
    expect(keys).toHaveLength(0);
  });

  it("AC-WAL-2/AC-WAL-9: reports an unknown outcome, shows the server balance and retries with the same key", async () => {
    const user = userEvent.setup();
    let attempts = 0;
    const { keys } = stubServer((server) => {
      // The first request is applied but its response is lost.
      server.balance = 40;
      attempts += 1;
      return attempts === 1 ? Promise.reject(new TypeError("offline")) : applied(60, 40);
    });
    const { form, input, submit } = renderWallet();
    await balanceShows("100.00 PLAY");

    await user.type(input, "60.00");
    await user.click(submit());
    expect(await form.findByRole("alert")).toHaveTextContent(
      "We couldn’t confirm your withdrawal of 60.00 PLAY, so it may or may not have been applied.",
    );
    expect(form.queryByRole("status")).not.toBeInTheDocument();
    await balanceShows("40.00 PLAY");

    await user.click(form.getByRole("button", { name: "Retry" }));
    expect(await form.findByRole("status")).toHaveTextContent("Balance is now 40.00 PLAY.");
    expect(keys).toEqual([keys[0], keys[0]]);
  });

  it("treats an unrecognised 422 as a generic error", async () => {
    const user = userEvent.setup();
    stubServer(() => problem(422, "SOMETHING_ELSE"));
    const { form, input, submit } = renderWallet();

    await user.type(input, "5.00");
    await user.click(submit());
    expect(await form.findByRole("alert")).toHaveTextContent("Something went wrong.");
    expect(input).not.toHaveAttribute("aria-invalid", "true");
  });
});
