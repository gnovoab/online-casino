import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { TransactionPageResponse } from "../../api/client";
import { setStoredSession } from "../../auth/sessionStore";
import { TransactionHistory } from "./TransactionHistory";

type Entry = TransactionPageResponse["items"][number];

const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status });
const problem = (status: number, errorCode: string) => json({ errorCode }, status);

const entry = (type: Entry["type"], amount: number, balanceAfter: number): Entry => ({
  transactionId: `tx-${type}`,
  walletId: "11111111-1111-4111-8111-111111111111",
  type,
  amount,
  balanceAfter,
  createdAt: "2026-12-11T10:20:00Z",
});

const pageOf = (items: Entry[], page = 0, totalItems = items.length): TransactionPageResponse => ({
  items,
  page,
  pageSize: 20,
  totalItems,
  totalPages: Math.ceil(totalItems / 20),
});

/** Stubs fetch and records each requested history query string. */
function stubHistory(respond: (query: URLSearchParams) => Response | Promise<Response>) {
  const queries: URLSearchParams[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn((url: string) => {
      const query = new URL(url, "http://localhost").searchParams;
      queries.push(query);
      return Promise.resolve(respond(query));
    }),
  );
  return queries;
}

const table = () => screen.findByRole("table", { name: "Transaction history" });
const button = (name: string) => screen.getByRole("button", { name });
const change = (label: string, value: string) =>
  fireEvent.change(screen.getByLabelText(label), { target: { value } });

describe("TransactionHistory", () => {
  beforeEach(() => {
    setStoredSession({ accessToken: "jwt", expiresAt: Date.now() + 900_000, lastLoginAt: null });
  });

  afterEach(() => {
    cleanup();
    setStoredSession(null);
    vi.unstubAllGlobals();
  });

  it("lists all five movement types in API order with signed amount, time and balance", async () => {
    const queries = stubHistory(() =>
      json(
        pageOf([
          entry("REFUND", 5, 1100),
          entry("PAYOUT", 100, 1095),
          entry("WAGER", 10, 995),
          entry("WITHDRAWAL", 245, 1005),
          entry("DEPOSIT", 1250, 1250),
        ]),
      ),
    );
    render(<TransactionHistory />);
    expect(screen.getByRole("region", { name: "Loading transaction history" })).toBeInTheDocument();

    const rows = within(await table())
      .getAllByRole("row")
      .slice(1);
    const cells = rows.map((row) =>
      within(row)
        .getAllByRole("cell")
        .map((cell) => cell.textContent),
    );
    const time = "11 Dec 2026, 10:20 UTC";
    expect(cells).toEqual([
      [time, "REFUND", "+5.00 PLAY", "1,100.00 PLAY"],
      [time, "PAYOUT", "+100.00 PLAY", "1,095.00 PLAY"],
      [time, "WAGER", "−10.00 PLAY", "995.00 PLAY"],
      [time, "WITHDRAWAL", "−245.00 PLAY", "1,005.00 PLAY"],
      [time, "DEPOSIT", "+1,250.00 PLAY", "1,250.00 PLAY"],
    ]);
    expect(queries[0].toString()).toBe("page=0&pageSize=20");
  });

  it("pages with the keyboard and returns to page one when the balance changes", async () => {
    const user = userEvent.setup();
    const queries = stubHistory((query) =>
      json(pageOf([entry("DEPOSIT", 1, 1)], Number(query.get("page")), 21)),
    );
    render(<TransactionHistory />);
    await table();
    expect(screen.getByText("Page 1 of 2 (21 total)")).toHaveAttribute("aria-live", "polite");
    expect(button("Previous")).toHaveAttribute("aria-disabled", "true");

    button("Next").focus();
    await user.keyboard("{Enter}");
    expect(await screen.findByText("Page 2 of 2 (21 total)")).toBeInTheDocument();
    expect(button("Next")).toHaveAttribute("aria-disabled", "true");
    expect(button("Next")).toHaveFocus();
    await user.keyboard("{Enter}");
    expect(queries).toHaveLength(2);
    await user.click(button("Previous"));
    expect(await screen.findByText("Page 1 of 2 (21 total)")).toBeInTheDocument();
    await user.click(button("Next"));
    await screen.findByText("Page 2 of 2 (21 total)");

    act(() => void window.dispatchEvent(new Event("casino:balance-changed")));
    expect(await screen.findByText("Page 1 of 2 (21 total)")).toBeInTheDocument();
    expect(queries.at(-1)?.get("page")).toBe("0");
  });

  it("applies type and UTC date filters, shows the filtered empty state and clears", async () => {
    const user = userEvent.setup();
    const queries = stubHistory((query) =>
      json(pageOf(query.has("type") ? [] : [entry("DEPOSIT", 1, 1)])),
    );
    render(<TransactionHistory />);
    await table();

    await user.selectOptions(screen.getByLabelText("Type"), "WAGER");
    change("From (UTC)", "2026-12-01T00:00");
    change("To (UTC)", "2026-12-31T23:59");
    await user.click(button("Apply Filters"));
    expect(await screen.findByText("No transactions match your filters.")).toBeInTheDocument();
    expect(Object.fromEntries(queries[1])).toEqual({
      type: "WAGER",
      from: "2026-12-01T00:00:00Z",
      to: "2026-12-31T23:59:59.999999Z",
      page: "0",
      pageSize: "20",
    });

    await user.click(screen.getAllByRole("button", { name: "Clear Filters" })[1]);
    await table();
    expect(screen.getByLabelText("Type")).toHaveValue("");
    expect(queries[2].toString()).toBe("page=0&pageSize=20");
  });

  it("rejects a reversed range before querying and maps the server's range error", async () => {
    const user = userEvent.setup();
    const queries = stubHistory((query) =>
      query.has("from") ? problem(400, "INVALID_DATE_RANGE") : json(pageOf([])),
    );
    render(<TransactionHistory />);
    await screen.findByRole("button", { name: "Make a Deposit" });

    change("From (UTC)", "2026-12-31T00:00");
    change("To (UTC)", "2026-12-01T00:00");
    await user.click(button("Apply Filters"));
    expect(screen.getByRole("alert")).toHaveTextContent(
      "Start date must be on or before end date.",
    );
    expect(screen.getByLabelText("To (UTC)")).toHaveAttribute("aria-invalid", "true");
    expect(queries).toHaveLength(1);

    change("To (UTC)", "");
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    await user.click(button("Apply Filters"));
    expect(await screen.findByRole("alert")).toHaveTextContent("Start date must be on or before");
  });

  it("ignores paging while a narrower filter is loading and keeps focus", async () => {
    const user = userEvent.setup();
    let release: (response: Response) => void = () => {};
    const queries = stubHistory((query) =>
      query.has("type")
        ? new Promise<Response>((resolve) => (release = resolve))
        : json(pageOf([entry("DEPOSIT", 1, 1)], Number(query.get("page")), 100)),
    );
    render(<TransactionHistory />);
    await table();
    await user.click(button("Next"));
    await screen.findByText("Page 2 of 5 (100 total)");

    await user.selectOptions(screen.getByLabelText("Type"), "WAGER");
    await user.click(button("Apply Filters"));
    expect(button("Previous")).toHaveAttribute("aria-disabled", "true");
    await user.click(button("Previous"));
    await user.click(button("Next"));
    expect(button("Next")).toHaveFocus();
    expect(button("Next")).toHaveAttribute("aria-disabled", "true");
    expect(queries).toHaveLength(3);

    await act(async () => release(json(pageOf([entry("WAGER", 1, 1)]))));
    expect(screen.getByText("Page 1 of 1 (1 total)")).toBeInTheDocument();
  });

  it.each(["From (UTC)", "To (UTC)"])("rejects a partly filled %s", async (label) => {
    const user = userEvent.setup();
    const queries = stubHistory(() => json(pageOf([entry("DEPOSIT", 1, 1)])));
    render(<TransactionHistory />);
    await table();
    const input = screen.getByLabelText(label);
    // jsdom never reports badInput, so stand in for the browser's partial entry.
    let badInput = true;
    Object.defineProperty(input, "validity", { get: () => ({ badInput }) });

    await user.click(button("Apply Filters"));
    expect(screen.getByRole("alert")).toHaveTextContent("Enter both a date and a time");
    expect(input).toHaveAttribute("aria-invalid", "true");
    expect(input).toHaveAccessibleDescription(/Enter both a date and a time/);
    expect(queries).toHaveLength(1);

    badInput = false;
    await user.click(button("Apply Filters"));
    await table();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
    expect(input).not.toHaveAttribute("aria-invalid");
    expect(queries).toHaveLength(2);
  });

  it("announces an empty result through a live region that was already mounted", async () => {
    const user = userEvent.setup();
    stubHistory((query) => json(pageOf(query.has("type") ? [] : [entry("DEPOSIT", 1, 1)])));
    render(<TransactionHistory />);
    const status = screen.getByRole("status");
    await table();
    expect(status).toBeEmptyDOMElement();

    await user.selectOptions(screen.getByLabelText("Type"), "WAGER");
    await user.click(button("Apply Filters"));
    expect(await within(status).findByText("No transactions match your filters.")).toBeVisible();
  });

  it("focuses the deposit amount from the new-account empty state", async () => {
    stubHistory(() => json(pageOf([])));
    render(
      <>
        <input id="deposit-amount" aria-label="Amount" />
        <TransactionHistory />
      </>,
    );
    await userEvent.click(await screen.findByRole("button", { name: "Make a Deposit" }));
    expect(screen.getByLabelText("Amount")).toHaveFocus();
    expect(screen.queryByRole("navigation")).not.toBeInTheDocument();
  });

  it.each([
    ["a server error", () => problem(503, "SERVICE_UNAVAILABLE")],
    ["a non-exclusion 403", () => problem(403, "FORBIDDEN")],
    ["a malformed body", () => json({ items: "nope" })],
    ["a network failure", () => Promise.reject(new TypeError("offline"))],
  ])("shows Retry after %s and recovers", async (_name, failure) => {
    let failing = true;
    stubHistory(() => (failing ? failure() : json(pageOf([entry("DEPOSIT", 1, 1)]))));
    render(<TransactionHistory />);
    expect(await screen.findByRole("alert")).toHaveTextContent(
      "We couldn’t load your transaction history right now.",
    );
    failing = false;
    await userEvent.click(button("Retry"));
    expect(await table()).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });
});
