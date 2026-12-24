import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type {
  BetPageResponse,
  BetResponse,
  BetStatus,
  MatchListResponse,
} from "../../api/football";
import { getStoredSession, setStoredSession, wipeSession } from "../../auth/sessionStore";
import { renderRouter } from "../../test/renderRouter";
import { FootballPage } from "./FootballPage";
import { BET_STATUS_META } from "./footballState";

const OPEN_MATCH: MatchListResponse = {
  generatedAt: "2026-12-17T12:05:30Z",
  page: 0,
  pageSize: 20,
  totalItems: 1,
  totalPages: 1,
  items: [
    {
      seriesId: "vf-001",
      competitionId: "virtual-league-s1",
      competitionName: "Virtual Soccer League — Slice 1",
      homeTeam: "Northbridge FC",
      awayTeam: "Riverside Athletic",
      kickoffAt: "2026-12-17T13:30:00Z",
      markets: [
        {
          marketId: "1X2",
          name: "Match Result (1X2)",
          status: "OPEN",
          selections: [
            {
              selectionCode: "HOME",
              status: "OPEN",
              odds: "2.10",
              oddsVersion: 1,
              validUntil: "2026-12-17T12:06:00Z",
            },
            {
              selectionCode: "DRAW",
              status: "OPEN",
              odds: "3.40",
              oddsVersion: 1,
              validUntil: "2026-12-17T12:06:00Z",
            },
            {
              selectionCode: "AWAY",
              status: "OPEN",
              odds: "3.25",
              oddsVersion: 1,
              validUntil: "2026-12-17T12:06:00Z",
            },
          ],
        },
        {
          marketId: "EXPIRED_MARKET",
          name: "Expired market",
          status: "EXPIRED",
          selections: [
            {
              selectionCode: "OVER",
              status: "EXPIRED",
              odds: "1.80",
              oddsVersion: 2,
              validUntil: "2026-12-17T12:00:00Z",
            },
          ],
        },
        {
          marketId: "SUSPENDED_MARKET",
          name: "Suspended market",
          status: "SUSPENDED",
          selections: [
            {
              selectionCode: "BTTS",
              status: "SUSPENDED",
              odds: "1.90",
              oddsVersion: 1,
              validUntil: "2026-12-17T12:06:00Z",
            },
          ],
        },
        {
          marketId: "CLOSED_MARKET",
          name: "Closed market",
          status: "CLOSED",
          selections: [
            {
              selectionCode: "HOME",
              status: "CLOSED",
              odds: "1.50",
              oddsVersion: 1,
              validUntil: "2026-12-17T12:06:00Z",
            },
          ],
        },
        {
          marketId: "HT",
          name: "Next team to score",
          status: "OPEN",
          selections: [
            {
              selectionCode: "HOME",
              status: "SUSPENDED",
              odds: "1.70",
              oddsVersion: 1,
              validUntil: "2026-12-17T12:06:00Z",
            },
          ],
        },
      ],
    },
  ],
};

const EMPTY_BETS: BetPageResponse = {
  items: [],
  page: 0,
  pageSize: 20,
  totalItems: 0,
  totalPages: 0,
};

const betOf = (overrides: Partial<BetResponse> = {}): BetResponse => ({
  betId: "0193c9e0-7c4b-7a10-9f11-2a3b4c5d6e7f",
  status: "OPEN",
  currency: "PLAY",
  seriesId: "vf-001",
  marketId: "1X2",
  selectionCode: "HOME",
  stake: 2.5,
  acceptedOdds: "2.10",
  oddsVersion: 1,
  homeTeam: "Northbridge FC",
  awayTeam: "Riverside Athletic",
  kickoffAt: "2026-12-17T13:30:00Z",
  createdAt: "2026-12-17T12:05:31Z",
  updatedAt: "2026-12-17T12:05:31Z",
  ...overrides,
});

const problem = (status: number, errorCode: string, extra: Record<string, unknown> = {}) =>
  jsonResponse(status, {
    type: "about:blank",
    title: "Error",
    status,
    detail: "internal stack trace detail that must not leak",
    errorCode,
    ...extra,
  });

function jsonResponse(status: number, body: unknown, headers: Record<string, string> = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", ...headers },
  });
}

function makeHandler(
  opts: {
    matches?: () => Response | Promise<Response>;
    betsList?: (url: string) => Response | Promise<Response>;
    post?: (init?: RequestInit) => Response | Promise<Response>;
    betGet?: (url: string) => Response | Promise<Response>;
  } = {},
) {
  return (url: string, init?: RequestInit): Response | Promise<Response> => {
    const method = init?.method ?? "GET";
    if (url.startsWith("/v1/matches")) {
      return opts.matches ? opts.matches() : jsonResponse(200, OPEN_MATCH);
    }
    if (url.startsWith("/v1/bets/") && method === "GET") {
      return opts.betGet ? opts.betGet(url) : jsonResponse(404, { errorCode: "BET_NOT_FOUND" });
    }
    if (url.startsWith("/v1/bets")) {
      if (method === "POST") {
        return opts.post ? opts.post(init) : jsonResponse(201, betOf());
      }
      return opts.betsList ? opts.betsList(url) : jsonResponse(200, EMPTY_BETS);
    }
    return jsonResponse(404, { errorCode: "NOT_FOUND" });
  };
}

function stubFetch(handler: ReturnType<typeof makeHandler>) {
  const calls: { url: string; init?: RequestInit }[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn((input: string | URL | Request, init?: RequestInit) => {
      const url =
        typeof input === "string"
          ? input
          : input instanceof URL
            ? input.pathname + input.search
            : input.url;
      calls.push({ url, init });
      return Promise.resolve(handler(url, init));
    }),
  );
  return calls;
}

const postCalls = (calls: { url: string; init?: RequestInit }[]) =>
  calls.filter((call) => call.url === "/v1/bets" && call.init?.method === "POST");
const getIdempotencyKey = (call: { init?: RequestInit }) =>
  (call.init?.headers as Record<string, string>)["Idempotency-Key"];

function renderPage() {
  return render(
    <MemoryRouter>
      <FootballPage />
    </MemoryRouter>,
  );
}

async function selectHome(user: ReturnType<typeof userEvent.setup>, stake = "2.50") {
  const button = await screen.findByRole("button", { name: /Home\s*2\.10/ });
  await user.click(button);
  const input = screen.getByLabelText("Stake (PLAY credits)");
  if (stake) await user.type(input, stake);
  return input;
}

async function placeBet(user: ReturnType<typeof userEvent.setup>, stake = "2.50") {
  await selectHome(user, stake);
  await user.click(screen.getByRole("button", { name: "Place bet" }));
}

const outcomeSection = () =>
  screen.getByRole("heading", { name: "Latest bet result" }).closest("section") as HTMLElement;

describe("FootballPage", () => {
  beforeEach(() => {
    setStoredSession({
      accessToken: "jwt-football",
      expiresAt: Date.now() + 900_000,
      lastLoginAt: null,
    });
  });

  afterEach(() => {
    cleanup();
    setStoredSession(null);
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("loads fixtures, disables non-OPEN markets, and supports single-selection betslip", async () => {
    const user = userEvent.setup();
    let resolveMatches: (response: Response) => void = () => undefined;
    const pendingMatches = new Promise<Response>((resolve) => {
      resolveMatches = resolve;
    });
    stubFetch(makeHandler({ matches: () => pendingMatches }));
    renderPage();

    expect(screen.getByRole("heading", { level: 1, name: "Virtual Football" })).toBeInTheDocument();
    expect(screen.getAllByRole("heading", { level: 1 })).toHaveLength(1);
    expect(screen.getByRole("note")).toHaveTextContent(/PLAY credits.*no cash value/i);
    expect(screen.getByRole("region", { name: "Loading fixtures" })).toHaveAttribute(
      "aria-busy",
      "true",
    );

    resolveMatches(jsonResponse(200, OPEN_MATCH));
    expect(
      await screen.findByRole("heading", {
        level: 3,
        name: "Northbridge FC vs Riverside Athletic",
      }),
    ).toBeInTheDocument();
    expect(screen.getByText("Virtual Soccer League — Slice 1")).toBeInTheDocument();

    const home = screen.getByRole("button", { name: /Home\s*2\.10/ });
    const draw = screen.getByRole("button", { name: /Draw\s*3\.40/ });
    const away = screen.getByRole("button", { name: /Away\s*3\.25/ });
    expect(home).not.toBeDisabled();
    expect(draw).not.toBeDisabled();
    expect(away).not.toBeDisabled();

    const expired = screen.getByRole("button", { name: /Over\s*1\.80/i });
    expect(expired).toBeDisabled();
    expect(expired).toHaveTextContent(/Expired — unavailable/);
    const suspended = screen.getByRole("button", { name: /BTTS\s*1\.90/i });
    expect(suspended).toBeDisabled();
    expect(suspended).toHaveTextContent(/Suspended — unavailable/);
    const closed = screen.getByRole("button", { name: /Home\s*1\.50/ });
    expect(closed).toBeDisabled();
    expect(closed).toHaveTextContent(/Closed — no bets/);
    const selectionSuspended = screen.getByRole("button", { name: /Home\s*1\.70/ });
    expect(selectionSuspended).toBeDisabled();
    expect(selectionSuspended).toHaveTextContent(/Suspended — unavailable/);

    expect(screen.getByText(/Select an open selection from a fixture above/)).toBeInTheDocument();
    expect(await screen.findByText(/No bets yet\./)).toBeInTheDocument();

    await user.click(home);
    expect(home).toHaveAttribute("aria-pressed", "true");
    const betslip = screen
      .getByRole("heading", { name: "Betslip — single bet" })
      .closest("section") as HTMLElement;
    expect(betslip).toHaveTextContent(/Play-money only: stakes are in PLAY credits/);
    expect(betslip).toHaveTextContent("Match Result (1X2) (1X2)");
    expect(betslip).toHaveTextContent("Home (HOME)");
    expect(betslip).toHaveTextContent("2.10 (version 1)");

    await user.click(draw);
    expect(draw).toHaveAttribute("aria-pressed", "true");
    expect(home).toHaveAttribute("aria-pressed", "false");
    expect(
      screen.getByRole("heading", { name: "Betslip — single bet" }).closest("section"),
    ).toHaveTextContent("Draw (DRAW)");

    await user.click(screen.getByRole("button", { name: "Clear selection" }));
    expect(screen.getByText(/Select an open selection from a fixture above/)).toBeInTheDocument();
  });

  it("shows fixture loading errors with Retry, refresh failure without losing fixtures, empty and malformed states", async () => {
    const user = userEvent.setup();
    let matchesResponse = 0;
    stubFetch(
      makeHandler({
        matches: () => {
          matchesResponse += 1;
          if (matchesResponse === 1) return problem(503, "SERVICE_UNAVAILABLE");
          if (matchesResponse === 2) return jsonResponse(200, OPEN_MATCH);
          if (matchesResponse === 3) return problem(503, "SERVICE_UNAVAILABLE");
          if (matchesResponse === 4)
            return jsonResponse(200, { ...OPEN_MATCH, items: [], totalItems: 0 });
          return problem(503, "SERVICE_UNAVAILABLE");
        },
      }),
    );
    renderPage();

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent(/couldn't load football fixtures/i);
    expect(alert).not.toHaveTextContent(/stack trace|SERVICE_UNAVAILABLE/i);
    await user.click(within(alert).getByRole("button", { name: "Retry" }));
    expect(
      await screen.findByRole("heading", {
        level: 3,
        name: "Northbridge FC vs Riverside Athletic",
      }),
    ).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Refresh fixtures" }));
    expect(await screen.findByRole("alert")).toHaveTextContent(
      /couldn't refresh football fixtures/i,
    );
    expect(
      screen.getByRole("heading", { level: 3, name: "Northbridge FC vs Riverside Athletic" }),
    ).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Retry" }));
    expect(await screen.findByText("No fixtures are available right now.")).toBeInTheDocument();
    expect(screen.queryByRole("heading", { level: 3 })).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Refresh fixtures" }));
    expect(await screen.findByRole("alert")).toHaveTextContent(
      /couldn't refresh football fixtures/i,
    );
  });

  it("treats a malformed fixtures body as a load error", async () => {
    stubFetch(makeHandler({ matches: () => jsonResponse(200, { items: "not-an-array" }) }));
    renderPage();
    expect(await screen.findByRole("alert")).toHaveTextContent(/couldn't load football fixtures/i);
  });

  it("validates the stake inline, focuses the input, and never posts an invalid bet", async () => {
    const user = userEvent.setup();
    const calls = stubFetch(makeHandler());
    renderPage();
    const input = await selectHome(user, "");
    const place = screen.getByRole("button", { name: "Place bet" });

    await user.click(place);
    expect(screen.getByText("Enter a stake in PLAY credits.")).toBeInTheDocument();
    expect(input).toHaveAttribute("aria-invalid", "true");
    expect(input).toHaveAttribute("aria-describedby", "football-stake-hint football-stake-error");
    expect(input).toHaveFocus();

    await user.type(input, "2.501");
    await user.click(place);
    expect(
      screen.getByText("Enter a stake using numbers with up to 2 decimal places."),
    ).toBeInTheDocument();

    await user.clear(input);
    await user.type(input, "10000.01");
    await user.click(place);
    expect(screen.getByText(/between 0\.01 and 10,000\.00 PLAY credits/)).toBeInTheDocument();

    expect(postCalls(calls)).toHaveLength(0);
  });

  it("confirms placement only on OPEN, sends the REQ-FB-017 payload with Idempotency-Key, clears the slip and refreshes history", async () => {
    const user = userEvent.setup();
    let placed = false;
    const created = betOf();
    const calls = stubFetch(
      makeHandler({
        betsList: () =>
          jsonResponse(
            200,
            placed ? { ...EMPTY_BETS, items: [created], totalItems: 1, totalPages: 1 } : EMPTY_BETS,
          ),
        post: () => {
          placed = true;
          return jsonResponse(201, created);
        },
      }),
    );
    const balanceListener = vi.fn();
    window.addEventListener("casino:balance-changed", balanceListener);
    try {
      renderPage();
      await placeBet(user);

      const posts = postCalls(calls);
      expect(posts).toHaveLength(1);
      expect(posts[0].url).toBe("/v1/bets");
      const headers = posts[0].init?.headers as Record<string, string>;
      expect(headers.Authorization).toBe("Bearer jwt-football");
      expect(headers["Content-Type"]).toBe("application/json");
      const key = headers["Idempotency-Key"];
      expect(key).toMatch(/^[\x21-\x7E]{8,128}$/);
      expect(JSON.parse(String(posts[0].init?.body))).toEqual({
        seriesId: "vf-001",
        marketId: "1X2",
        selectionCode: "HOME",
        stake: 2.5,
        expectedOdds: "2.10",
        oddsVersion: 1,
      });

      await waitFor(() => expect(screen.getByText("Latest bet result")).toBeInTheDocument());
      const section = outcomeSection();
      expect(within(section).getByRole("status")).toHaveTextContent(
        "Bet confirmed: Open — Accepted and open — awaiting settlement.",
      );
      expect(section).toHaveTextContent(created.betId);
      expect(section).toHaveTextContent("2.50 PLAY");
      expect(section).toHaveTextContent("2.10");
      expect(screen.queryByRole("button", { name: "Place bet" })).not.toBeInTheDocument();
      expect(balanceListener).toHaveBeenCalledTimes(1);
      await waitFor(() =>
        expect(calls.filter((c) => c.url.startsWith("/v1/bets?"))).toHaveLength(2),
      );
      expect(
        await screen.findByRole("article", { name: `Bet ${created.betId}` }),
      ).toHaveTextContent("Accepted and open — awaiting settlement.");
    } finally {
      window.removeEventListener("casino:balance-changed", balanceListener);
    }
  });

  it("treats a 200 replay of FAILED WAGER_NOT_COMMITTED as an honest failure, never as accepted", async () => {
    const user = userEvent.setup();
    const failed = betOf({ status: "FAILED", failureCode: "WAGER_NOT_COMMITTED" });
    stubFetch(makeHandler({ post: () => jsonResponse(200, failed) }));
    renderPage();
    await placeBet(user);

    const section = outcomeSection();
    const alert = within(section).getByRole("alert");
    expect(alert).toHaveTextContent("Bet status: Failed");
    expect(alert).toHaveTextContent(/earlier wager did not commit\. No bet was accepted\./);
    expect(section).not.toHaveTextContent(/Bet confirmed|Accepted and open/i);
    expect(within(section).queryByRole("status")).not.toBeInTheDocument();
  });

  it.each([
    ["PENDING_WAGER", /Pending wager/, /still in progress/i, true],
    ["WAGER_UNKNOWN", /Wager unknown/, /ambiguous.*Do not assume your balance changed/i, true],
    ["REJECTED_REFUND_PENDING", /Refund pending/, /not accepted.*being returned by refund/i, true],
    ["RECONCILIATION_REQUIRED", /Reconciliation required/, /manual reconciliation/i, false],
  ] as const)(
    "renders 202 %s honestly without claiming acceptance or changing balance",
    async (status, label, copy, canRefresh) => {
      const user = userEvent.setup();
      const bet = betOf({ status });
      const balanceListener = vi.fn();
      window.addEventListener("casino:balance-changed", balanceListener);
      try {
        stubFetch(makeHandler({ post: () => jsonResponse(202, bet) }));
        renderPage();
        await placeBet(user);

        const section = outcomeSection();
        const alert = within(section).getByRole("alert");
        expect(alert).toHaveTextContent(label);
        expect(alert).toHaveTextContent(copy);
        expect(section).not.toHaveTextContent(/Bet confirmed/i);
        expect(balanceListener).not.toHaveBeenCalled();
        if (canRefresh) {
          expect(
            within(section).getByRole("button", { name: "Refresh status" }),
          ).toBeInTheDocument();
        } else {
          expect(
            within(section).queryByRole("button", { name: "Refresh status" }),
          ).not.toBeInTheDocument();
        }
      } finally {
        window.removeEventListener("casino:balance-changed", balanceListener);
      }
    },
  );

  it("refreshes a pending outcome from GET /v1/bets/{betId} and surfaces refresh failures honestly", async () => {
    const user = userEvent.setup();
    const unknown = betOf({ betId: "bet-unknown", status: "WAGER_UNKNOWN" });
    let refreshCount = 0;
    const calls = stubFetch(
      makeHandler({
        post: () => jsonResponse(202, unknown),
        betGet: (url) => {
          expect(url).toBe("/v1/bets/bet-unknown");
          refreshCount += 1;
          if (refreshCount === 1) return jsonResponse(200, { ...unknown, status: "OPEN" });
          return problem(503, "SERVICE_UNAVAILABLE");
        },
      }),
    );
    renderPage();
    await placeBet(user);

    await user.click(within(outcomeSection()).getByRole("button", { name: "Refresh status" }));
    await waitFor(() =>
      expect(within(outcomeSection()).getByRole("status")).toHaveTextContent("Bet confirmed: Open"),
    );
    expect(
      within(outcomeSection()).queryByRole("button", { name: "Refresh status" }),
    ).not.toBeInTheDocument();

    // Make the bet pending again through a new placement to exercise the refresh failure path.
    await user.click(screen.getByRole("button", { name: /Home\s*2\.10/ }));
    await user.type(screen.getByLabelText("Stake (PLAY credits)"), "2.50");
    await user.click(screen.getByRole("button", { name: "Place bet" }));
    await waitFor(() =>
      expect(within(outcomeSection()).getByRole("alert")).toHaveTextContent("Wager unknown"),
    );
    await user.click(within(outcomeSection()).getByRole("button", { name: "Refresh status" }));
    expect(
      await screen.findByText(/couldn't refresh this bet status right now/),
    ).toBeInTheDocument();
    expect(within(outcomeSection()).getAllByRole("alert")[0]).toHaveTextContent("Wager unknown");
    expect(calls.filter((c) => c.url === "/v1/bets/bet-unknown")).toHaveLength(2);
  });

  it("reuses one Idempotency-Key across retries of the same intent, resets on edit or terminal outcome, and guards double-submit", async () => {
    const user = userEvent.setup();
    let postCount = 0;
    let resolvePending: (response: Response) => void = () => undefined;
    const calls = stubFetch(
      makeHandler({
        post: () => {
          postCount += 1;
          if (postCount === 1) return problem(503, "SERVICE_UNAVAILABLE");
          if (postCount === 2) return jsonResponse(201, betOf());
          if (postCount === 3) return problem(503, "SERVICE_UNAVAILABLE");
          if (postCount === 4)
            return new Promise<Response>((resolve) => (resolvePending = resolve));
          return jsonResponse(201, betOf({ betId: "second-bet" }));
        },
      }),
    );
    renderPage();

    await placeBet(user);
    expect(await screen.findByRole("alert")).toHaveTextContent(/temporarily unavailable/i);
    let posts = postCalls(calls);
    const firstKey = getIdempotencyKey(posts[0]);
    expect(firstKey).toBeTruthy();

    await user.click(screen.getByRole("button", { name: "Place bet" }));
    await waitFor(() => expect(postCalls(calls)).toHaveLength(2));
    posts = postCalls(calls);
    expect(getIdempotencyKey(posts[1])).toBe(firstKey);
    expect(posts[1].init?.body).toBe(posts[0].init?.body);
    await screen.findByText("Latest bet result");

    // New intent after terminal success gets a fresh key.
    await placeBet(user);
    await waitFor(() => expect(postCalls(calls)).toHaveLength(3));
    posts = postCalls(calls);
    const thirdKey = getIdempotencyKey(posts[2]);
    expect(thirdKey).not.toBe(firstKey);
    expect(await screen.findByRole("alert")).toHaveTextContent(/temporarily unavailable/i);

    // Editing the payload resets the pending key.
    await user.clear(screen.getByLabelText("Stake (PLAY credits)"));
    await user.type(screen.getByLabelText("Stake (PLAY credits)"), "3.00");
    await user.click(screen.getByRole("button", { name: "Place bet" }));
    await waitFor(() => expect(postCalls(calls)).toHaveLength(4));
    posts = postCalls(calls);
    expect(getIdempotencyKey(posts[3])).not.toBe(thirdKey);
    expect(screen.getByRole("button", { name: "Placing bet..." })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Placing bet..." })).toHaveAttribute(
      "aria-busy",
      "true",
    );
    fireEvent.click(screen.getByRole("button", { name: "Placing bet..." }));
    expect(postCalls(calls)).toHaveLength(4);

    await act(async () => resolvePending(jsonResponse(201, betOf({ betId: "second-bet" }))));
    await waitFor(() => expect(outcomeSection()).toHaveTextContent("Bet confirmed: Open"));
    expect(getStoredSession()?.accessToken).toBe("jwt-football");
  });

  it("maps placement ProblemDetail errors to safe copy, focuses stake errors, and honors 429 Retry-After", async () => {
    const user = userEvent.setup();
    let response: () => Response | Promise<Response> = () =>
      problem(400, "VALIDATION_ERROR", { fieldErrors: [{ field: "stake", message: "secret" }] });
    stubFetch(makeHandler({ post: () => response() }));
    renderPage();

    await placeBet(user);
    expect(await screen.findByRole("alert")).toHaveTextContent(
      "Please correct the highlighted stake and try again.",
    );
    await waitFor(() => expect(screen.getByLabelText("Stake (PLAY credits)")).toHaveFocus());
    expect(screen.getByText(/Enter a stake between 0\.01 and 10,000\.00/)).toBeInTheDocument();
    expect(screen.queryByText(/secret|stack trace/)).not.toBeInTheDocument();

    for (const [status, code, expected] of [
      [400, "VALIDATION_ERROR", /check your bet details/i],
      [409, "ODDS_MISMATCH", /odds changed/i],
      [422, "INSUFFICIENT_FUNDS", /Not enough PLAY credits/i],
      [404, "SELECTION_NOT_FOUND", /no longer available/i],
      [503, "SERVICE_UNAVAILABLE", /temporarily unavailable/i],
      [500, "UNKNOWN", /unexpected error/i],
    ] as const) {
      response = () => problem(status, code);
      await user.click(screen.getByRole("button", { name: "Place bet" }));
      expect(await screen.findByRole("alert")).toHaveTextContent(expected);
    }

    response = () => problem(429, "RATE_LIMIT_EXCEEDED", {});
    await user.click(screen.getByRole("button", { name: "Place bet" }));
    const rateAlert = await screen.findByRole("alert");
    expect(rateAlert).toHaveTextContent(/Too many requests\. Please wait a moment/);
  });

  it("disables placement during a 429 Retry-After cooldown and re-enables afterwards", async () => {
    const user = userEvent.setup();
    stubFetch(
      makeHandler({
        post: () =>
          new Response(
            JSON.stringify({
              type: "about:blank",
              title: "Too Many Requests",
              status: 429,
              detail: "slow down",
              errorCode: "RATE_LIMIT_EXCEEDED",
            }),
            {
              status: 429,
              headers: { "Content-Type": "application/problem+json", "Retry-After": "1" },
            },
          ),
      }),
    );
    renderPage();
    await placeBet(user);
    expect(await screen.findByRole("alert")).toHaveTextContent(
      "Too many requests. Please wait 1 second before trying again.",
    );
    const button = screen.getByRole("button", { name: "Place bet" });
    expect(button).toBeDisabled();
    await waitFor(() => expect(button).not.toBeDisabled(), { timeout: 2500 });
    expect(screen.getByRole("alert")).toHaveTextContent(/Too many requests\. Please wait a moment/);
  });

  it("handles network failures honestly and reuses the same key on safe retry", async () => {
    const user = userEvent.setup();
    let postCount = 0;
    const calls = stubFetch(
      makeHandler({
        post: () => {
          postCount += 1;
          if (postCount === 1) return Promise.reject(new TypeError("Failed to fetch"));
          return jsonResponse(201, betOf());
        },
      }),
    );
    renderPage();
    await placeBet(user);
    expect(await screen.findByRole("alert")).toHaveTextContent(/connection problem/i);
    expect(screen.queryByText("Bet confirmed")).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Place bet" }));
    await waitFor(() => expect(postCalls(calls)).toHaveLength(2));
    expect(getIdempotencyKey(postCalls(calls)[1])).toBe(getIdempotencyKey(postCalls(calls)[0]));
  });

  it("renders all honest bet-history states consistently with wallet outcomes, including payout presence", async () => {
    const statuses = Object.keys(BET_STATUS_META) as BetStatus[];
    const bets = statuses.map((status, index) =>
      betOf({
        betId: `00000000-0000-4000-8000-${String(index).padStart(12, "0")}`,
        status,
        selectionCode: index === 0 ? "CUSTOM" : "HOME",
        ...(status === "SETTLED_WON" || status === "SETTLED_WIN_PAYOUT_PENDING"
          ? { payoutAmount: 5.25 }
          : {}),
        ...(status === "FAILED" ? { failureCode: "INSUFFICIENT_FUNDS" } : {}),
      }),
    );
    stubFetch(
      makeHandler({
        betsList: () =>
          jsonResponse(200, {
            items: bets,
            page: 0,
            pageSize: 20,
            totalItems: bets.length,
            totalPages: 1,
          }),
      }),
    );
    renderPage();
    await screen.findByText(/Settled outcomes reflect the play-money wallet ledger/);
    for (const status of statuses) {
      expect(screen.getAllByText(BET_STATUS_META[status].label).length).toBeGreaterThan(0);
    }
    expect(screen.getByText(/There were not enough PLAY credits/)).toBeInTheDocument();
    expect(screen.getByText(/Selection lost; no payout is due/)).toBeInTheDocument();
    expect(
      screen.getByText(/Selection was voided; your stake refund has completed\./),
    ).toBeInTheDocument();
    expect(screen.getByText(/stake is being returned by refund\./)).toBeInTheDocument();
    expect(screen.getAllByText("5.25 PLAY")).toHaveLength(2);
    expect(screen.getAllByText("2.50 PLAY")).toHaveLength(bets.length);
    expect(screen.getByText(/1X2 · CUSTOM/)).toBeInTheDocument();
  });

  it("handles empty, failed, malformed, refreshed, and paginated bet history", async () => {
    const user = userEvent.setup();
    let mode = "error";
    let lastBetsUrl = "";
    const pageBet = betOf({ betId: "page-bet", status: "SETTLED_WON", payoutAmount: 5.25 });
    stubFetch(
      makeHandler({
        betsList: (url) => {
          lastBetsUrl = url;
          if (mode === "error") return problem(503, "SERVICE_UNAVAILABLE");
          if (mode === "malformed") return jsonResponse(200, { items: null });
          if (mode === "refresh-error") return problem(503, "SERVICE_UNAVAILABLE");
          if (url.includes("page=1")) {
            return jsonResponse(200, {
              items: [pageBet],
              page: 1,
              pageSize: 20,
              totalItems: 21,
              totalPages: 2,
            });
          }
          return jsonResponse(200, {
            items: [betOf({ betId: "bet-1", status: "SETTLED_LOST" }), pageBet],
            page: 0,
            pageSize: 20,
            totalItems: 21,
            totalPages: 2,
          });
        },
      }),
    );
    renderPage();

    expect(await screen.findByRole("alert")).toHaveTextContent(
      /couldn't load your bet history right now/i,
    );
    mode = "ok";
    await user.click(within(screen.getByRole("alert")).getByRole("button", { name: "Retry" }));
    expect(await screen.findByRole("article", { name: "Bet bet-1" })).toBeInTheDocument();
    expect(screen.getByText("Page 1 of 2 (21 bets)")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Previous" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Next" })).not.toBeDisabled();

    await user.click(screen.getByRole("button", { name: "Next" }));
    expect(await screen.findByRole("article", { name: "Bet page-bet" })).toBeInTheDocument();
    expect(lastBetsUrl).toContain("page=1");
    expect(screen.getByText("Page 2 of 2 (21 bets)")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Next" })).toBeDisabled();

    mode = "refresh-error";
    await user.click(screen.getByRole("button", { name: "Refresh bets" }));
    expect(await screen.findByRole("alert")).toHaveTextContent(
      /couldn't refresh your bet history/i,
    );
    expect(screen.getByRole("article", { name: "Bet page-bet" })).toBeInTheDocument();

    mode = "malformed";
    await user.click(within(screen.getByRole("alert")).getByRole("button", { name: "Retry" }));
    await waitFor(() =>
      expect(screen.getByRole("alert")).toHaveTextContent(/couldn't refresh your bet history/i),
    );
  });

  it("handles history refresh retry returning to success and Previous pagination", async () => {
    const user = userEvent.setup();
    let failRefresh = false;
    stubFetch(
      makeHandler({
        betsList: (url) => {
          if (failRefresh) return problem(503, "SERVICE_UNAVAILABLE");
          return jsonResponse(200, {
            items: [betOf({ betId: url.includes("page=1") ? "bet-p1" : "bet-p0" })],
            page: url.includes("page=1") ? 1 : 0,
            pageSize: 20,
            totalItems: 21,
            totalPages: 2,
          });
        },
      }),
    );
    renderPage();
    expect(await screen.findByRole("article", { name: "Bet bet-p0" })).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Next" }));
    expect(await screen.findByRole("article", { name: "Bet bet-p1" })).toBeInTheDocument();
    failRefresh = true;
    await user.click(screen.getByRole("button", { name: "Refresh bets" }));
    expect(await screen.findByRole("alert")).toHaveTextContent(/couldn't refresh/);
    failRefresh = false;
    await user.click(within(screen.getByRole("alert")).getByRole("button", { name: "Retry" }));
    await waitFor(() => expect(screen.queryByRole("alert")).not.toBeInTheDocument());
    await user.click(screen.getByRole("button", { name: "Previous" }));
    expect(await screen.findByRole("article", { name: "Bet bet-p0" })).toBeInTheDocument();
  });

  it("redirects guests to login with returnTo and blocks self-excluded players fail-closed", async () => {
    vi.stubGlobal(
      "fetch",
      vi
        .fn()
        .mockImplementation(() =>
          Promise.resolve(jsonResponse(401, { errorCode: "INVALID_REFRESH_TOKEN" })),
        ),
    );
    const guest = renderRouter("/football");
    await waitFor(() => expect(guest.router.state.location.pathname).toBe("/login"));
    expect(guest.router.state.location.search).toBe("?returnTo=%2Ffootball");
    cleanup();

    wipeSession(true);
    const excluded = renderRouter("/football");
    await waitFor(() =>
      expect(excluded.router.state.location.pathname).toBe("/responsible-gambling"),
    );
    expect(
      await screen.findByRole("heading", { level: 1, name: /Responsible Gambling & Support/ }),
    ).toBeInTheDocument();
    expect(screen.getByRole("alert")).toHaveTextContent(/self-exclusion is now active/i);
  });

  it("clears the session and redirects on a 403 SELF_EXCLUDED placement response", async () => {
    const user = userEvent.setup();
    const wallet = {
      walletId: "w-1",
      playerId: "p-1",
      balance: 10,
      currency: "PLAY",
      updatedAt: "2026-12-17T12:00:00Z",
    };
    vi.stubGlobal(
      "fetch",
      vi.fn((input: string | URL | Request, init?: RequestInit) => {
        const url = typeof input === "string" ? input : input.toString();
        if (url === "/v1/auth/refresh") {
          return Promise.resolve(
            jsonResponse(200, {
              accessToken: "jwt-session",
              tokenType: "Bearer",
              expiresInSeconds: 900,
              lastLoginAt: null,
            }),
          );
        }
        if (url === "/v1/wallets/me") return Promise.resolve(jsonResponse(200, wallet));
        if (url.startsWith("/v1/matches")) return Promise.resolve(jsonResponse(200, OPEN_MATCH));
        if (url.startsWith("/v1/bets") && init?.method === "POST") {
          return Promise.resolve(problem(403, "SELF_EXCLUDED"));
        }
        if (url.startsWith("/v1/bets")) return Promise.resolve(jsonResponse(200, EMPTY_BETS));
        return Promise.resolve(jsonResponse(404, { errorCode: "NOT_FOUND" }));
      }),
    );
    const { router } = renderRouter("/football");
    expect(
      await screen.findByRole("heading", { level: 1, name: "Virtual Football" }),
    ).toBeInTheDocument();
    await selectHome(user);
    await user.click(screen.getByRole("button", { name: "Place bet" }));
    await waitFor(() => expect(router.state.location.pathname).toBe("/responsible-gambling"));
    expect(getStoredSession()).toBeNull();
    expect(await screen.findByRole("alert")).toHaveTextContent(/self-exclusion is now active/i);
  });
});
