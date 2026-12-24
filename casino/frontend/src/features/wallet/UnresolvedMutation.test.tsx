import { cleanup, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { AuthProvider } from "../../auth/AuthProvider";
import { getStoredSession, setStoredSession, wipeSession } from "../../auth/sessionStore";
import { renderRouter } from "../../test/renderRouter";
import { WalletPage } from "./WalletPage";

const PLAYER_A = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const PLAYER_B = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const HOUR = 3_600_000;

const json = (body: unknown, status = 200, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", ...headers },
  });

const problem = (status: number, errorCode: string, headers: Record<string, string> = {}) =>
  json({ type: "about:blank", title: "Error", status, errorCode }, status, headers);

const offline = () => Promise.reject(new TypeError("offline"));

const applied = () =>
  json({
    transactionId: "33333333-3333-4333-8333-333333333333",
    walletId: "11111111-1111-4111-8111-111111111111",
    type: "WITHDRAWAL",
    amount: 60,
    balanceAfter: 40,
    createdAt: "2026-12-11T10:20:00Z",
  });

type Reply = () => Response | Promise<Response>;

/** Each mutation takes the next reply; the last one repeats. */
function stubServer(...replies: Reply[]) {
  const sent: { key: string; amount: number }[] = [];
  const reads = { balance: 0 };
  vi.stubGlobal(
    "fetch",
    vi.fn((url: string, init?: RequestInit) => {
      if (init?.method === "POST" && url.startsWith("/v1/wallets/me/")) {
        const { amount } = JSON.parse(String(init.body)) as { amount: number };
        sent.push({ key: (init.headers as Record<string, string>)["Idempotency-Key"], amount });
        return Promise.resolve(replies[Math.min(sent.length, replies.length) - 1]());
      }
      if (url !== "/v1/wallets/me") return Promise.resolve(problem(401, "UNAUTHORIZED"));
      reads.balance += 1;
      return Promise.resolve(
        json({
          walletId: "11111111-1111-4111-8111-111111111111",
          playerId: PLAYER_A,
          balance: 100,
          currency: "PLAY",
          updatedAt: "2026-12-11T10:20:00Z",
        }),
      );
    }),
  );
  return { sent, reads };
}

const tokenFor = (sub: string) => `header.${btoa(JSON.stringify({ sub }))}.signature`;

const signIn = (sub: string) =>
  setStoredSession({
    accessToken: tokenFor(sub),
    expiresAt: Date.now() + 900_000,
    lastLoginAt: null,
  });

const OPERATIONS = [
  { name: "deposit", title: "Simulated Deposit", submit: "Deposit Play-Money" },
  { name: "withdrawal", title: "Simulated Withdrawal", submit: "Withdraw Play-Money" },
];

describe.each(OPERATIONS)("WalletPage unresolved $name", ({ name, title, submit }) => {
  const user = userEvent.setup();

  function renderWallet() {
    render(
      <MemoryRouter>
        <AuthProvider>
          <WalletPage />
        </AuthProvider>
      </MemoryRouter>,
    );
    const form = within(screen.getByRole("region", { name: title }));
    const input = () => form.getByLabelText("Amount (PLAY)");
    return {
      form,
      input,
      retry: () => user.click(form.getByRole("button", { name: "Retry" })),
      submitAmount: async (amount: string) => {
        await user.clear(input());
        await user.type(input(), amount);
        await user.click(form.getByRole("button", { name: submit }));
      },
    };
  }

  /** Leaves the page (or reloads it): component state is lost, sessionStorage is not. */
  function revisit() {
    cleanup();
    return renderWallet();
  }

  beforeEach(() => {
    window.sessionStorage.clear();
    signIn(PLAYER_A);
  });

  afterEach(() => {
    cleanup();
    setStoredSession(null);
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it("keeps the key and amount across a remount, without a token, and clears them on success", async () => {
    const { sent } = stubServer(offline, applied);
    await renderWallet().submitAmount("60.00");
    await screen.findByRole("alert");

    const stored = JSON.stringify({ ...window.sessionStorage });
    expect(stored).toContain(sent[0].key);
    expect(stored).not.toContain(getStoredSession()?.accessToken);

    const { form, retry } = revisit();
    expect(form.getByRole("alert")).toHaveTextContent(`your ${name} of 60.00 PLAY`);
    await retry();
    const success = await form.findByRole("status");
    expect(sent[1]).toEqual(sent[0]);
    expect(success.parentElement).toHaveFocus();
    expect(form.queryByRole("alert")).not.toBeInTheDocument();
    expect(window.sessionStorage).toHaveLength(0);
  });

  it("stores the key before the response arrives", async () => {
    const { sent } = stubServer(() => new Promise<Response>(() => undefined), applied);
    await renderWallet().submitAmount("60.00");

    const { retry } = revisit();
    await retry();
    await waitFor(() => expect(sent).toHaveLength(2));
    expect(sent[1]).toEqual(sent[0]);
  });

  it("asks before a different amount, and reuses the key for the same amount", async () => {
    const { sent } = stubServer(offline);
    await renderWallet().submitAmount("60.00");
    await screen.findByRole("alert");

    const { form, submitAmount } = revisit();
    await submitAmount("70.00");
    await user.click(screen.getByRole("button", { name: "Cancel" }));
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(sent).toHaveLength(1);

    await submitAmount("60");
    await waitFor(() => expect(sent).toHaveLength(2));
    expect(sent[1]).toEqual(sent[0]);

    await submitAmount("70.00");
    expect(screen.getByRole("dialog")).toHaveTextContent("both could apply");
    await user.click(screen.getByRole("button", { name: `Submit new ${name}` }));
    await waitFor(() => expect(sent).toHaveLength(3));
    expect(sent[2].amount).toBe(70);
    expect(sent[2].key).not.toBe(sent[0].key);
    await waitFor(() =>
      expect(form.getByRole("alert")).toHaveTextContent(`your ${name} of 70.00 PLAY`),
    );
  });

  it("keeps the earlier unresolved request when the confirmed new one is rejected", async () => {
    const { sent } = stubServer(offline, () => problem(422, "INSUFFICIENT_FUNDS"), applied);
    const { form, submitAmount, retry } = renderWallet();
    await submitAmount("60.00");
    await screen.findByRole("alert");
    await submitAmount("70.00");
    await user.click(screen.getByRole("button", { name: `Submit new ${name}` }));
    await waitFor(() => expect(sent).toHaveLength(2));

    await waitFor(() => expect(form.getByRole("button", { name: "Retry" })).toBeEnabled());
    await retry();
    await form.findByRole("status");
    expect(sent[2]).toEqual(sent[0]);
  });

  it("keeps the warning when Retry returns 429", async () => {
    const { sent } = stubServer(offline, () =>
      problem(429, "RATE_LIMIT_EXCEEDED", { "Retry-After": "30" }),
    );
    const { form, submitAmount, retry } = renderWallet();
    await submitAmount("60.00");
    await screen.findByRole("alert");
    await retry();

    await waitFor(() =>
      expect(form.getByRole("alert")).toHaveTextContent("Please wait 30 seconds"),
    );
    expect(form.getByRole("alert")).toHaveTextContent("may or may not have been applied");
    expect(form.getByRole("button", { name: "Retry" })).toBeDisabled();
    expect(form.getByRole("alert").parentElement).toHaveFocus();
    expect(sent[1]).toEqual(sent[0]);
    expect(window.sessionStorage).toHaveLength(1);
  });

  it("stops offering the same key after 23 hours and asks before a new one", async () => {
    vi.useFakeTimers({ toFake: ["Date"] });
    const start = Date.now();
    const { sent } = stubServer(offline);
    await renderWallet().submitAmount("60.00");
    await screen.findByRole("alert");

    vi.setSystemTime(start + 23 * HOUR - 60_000);
    const open = revisit();
    expect(open.form.getByRole("button", { name: "Retry" })).toBeInTheDocument();

    // The window closes while the page is open: clicking Retry must not send.
    vi.setSystemTime(start + 23 * HOUR + 60_000);
    await open.retry();
    expect(open.form.getByRole("alert")).toHaveTextContent("too old to retry safely");
    expect(open.form.queryByRole("button", { name: "Retry" })).not.toBeInTheDocument();
    expect(sent).toHaveLength(1);

    await open.submitAmount("60.00");
    await user.click(screen.getByRole("button", { name: `Submit new ${name}` }));
    await waitFor(() => expect(sent).toHaveLength(2));
    expect(sent[1].key).not.toBe(sent[0].key);
  });

  it("never offers one player's unresolved request to another, and clears it on a session wipe", async () => {
    stubServer(offline);
    await renderWallet().submitAmount("60.00");
    await screen.findByRole("alert");

    // Same tab, different player, with the first player's record still stored.
    cleanup();
    signIn(PLAYER_B);
    expect(revisit().form.queryByRole("alert")).not.toBeInTheDocument();
    cleanup();
    signIn(PLAYER_A);
    expect(revisit().form.getByRole("alert")).toBeInTheDocument();

    cleanup();
    wipeSession(false);
    expect(window.sessionStorage).toHaveLength(0);
  });

  it.each([
    ["a network failure", offline],
    ["a 503", () => problem(503, "SERVICE_UNAVAILABLE")],
    ["a 409", () => problem(409, "IDEMPOTENCY_KEY_CONFLICT")],
    ["a 422", () => problem(422, "INSUFFICIENT_FUNDS")],
  ])("re-reads the balance after %s", async (_label, reply) => {
    const { reads } = stubServer(reply);
    const { submitAmount } = renderWallet();
    await waitFor(() => expect(reads.balance).toBe(1));
    await submitAmount("60.00");
    await waitFor(() => expect(reads.balance).toBe(2));
  });

  it("clears the session, the stored key and the page on 403 SELF_EXCLUDED", async () => {
    stubServer(() => problem(403, "SELF_EXCLUDED"));
    const { router } = renderRouter("/wallet");
    const form = within(await screen.findByRole("region", { name: title }));
    await user.type(form.getByLabelText("Amount (PLAY)"), "60.00");
    await user.click(form.getByRole("button", { name: submit }));

    await waitFor(() => expect(router.state.location.pathname).toBe("/responsible-gambling"));
    expect(getStoredSession()).toBeNull();
    expect(window.sessionStorage).toHaveLength(0);
  });
});
