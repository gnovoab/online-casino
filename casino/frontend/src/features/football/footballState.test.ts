import { describe, expect, it } from "vitest";
import { ApiError } from "../../api/client";
import type { BetResponse, BetStatus } from "../../api/football";
import {
  BET_STATUS_META,
  availabilityLabel,
  describeFailureCode,
  describePlacementError,
  formatInstant,
  formatPlay,
  isPendingBetStatus,
  selectionLabel,
  statusSummary,
  validateStake,
} from "./footballState";

describe("footballState helpers", () => {
  it("validates stake input against PLAY-credit bounds and scale", () => {
    expect(validateStake("")).toEqual({ value: null, error: "Enter a stake in PLAY credits." });
    expect(validateStake("   ").error).toMatch(/Enter a stake/);
    expect(validateStake("abc").error).toMatch(/numbers with up to 2 decimal places/);
    expect(validateStake("2.501").error).toMatch(/up to 2 decimal places/);
    expect(validateStake("2.").error).toMatch(/up to 2 decimal places/);
    expect(validateStake("0").error).toMatch(/between 0\.01 and 10,000\.00/);
    expect(validateStake("0.00").error).toMatch(/between/);
    expect(validateStake("10000.01").error).toMatch(/between/);
    expect(validateStake("-1").error).toMatch(/up to 2 decimal places/);
    expect(validateStake("2.50")).toEqual({ value: 2.5, error: null });
    expect(validateStake("0.01")).toEqual({ value: 0.01, error: null });
    expect(validateStake(" 10000 ")).toEqual({ value: 10000, error: null });
  });

  it("maps availability, selection labels and formats", () => {
    expect(availabilityLabel("OPEN")).toBe("Open");
    expect(availabilityLabel("SUSPENDED")).toMatch(/Suspended.*unavailable/);
    expect(availabilityLabel("EXPIRED")).toMatch(/Expired.*unavailable/);
    expect(availabilityLabel("CLOSED")).toMatch(/Closed/);
    expect(selectionLabel("HOME")).toBe("Home");
    expect(selectionLabel("DRAW")).toBe("Draw");
    expect(selectionLabel("AWAY")).toBe("Away");
    expect(selectionLabel("CUSTOM")).toBe("CUSTOM");
    expect(formatPlay(2.5)).toBe("2.50 PLAY");
    expect(formatPlay(1234.5)).toBe("1,234.50 PLAY");
    expect(formatInstant("2026-12-17T13:30:00Z")).toMatch(/2026.*13:30.*UTC/);
    expect(formatInstant("not-a-date")).toBe("not-a-date");
  });

  it("defines honest copy for every bet status and failure code", () => {
    const statuses = Object.keys(BET_STATUS_META) as BetStatus[];
    expect(statuses).toHaveLength(12);
    for (const status of statuses) {
      expect(BET_STATUS_META[status].label).not.toBe("");
      expect(BET_STATUS_META[status].summary).not.toBe("");
    }
    expect(BET_STATUS_META.OPEN.summary).not.toMatch(/confirmed/i);
    expect(BET_STATUS_META.REJECTED_REFUND_PENDING.summary).toMatch(/not accepted/i);
    expect(
      isPendingBetStatus("WAGER_UNKNOWN") &&
        isPendingBetStatus("REJECTED_REFUND_PENDING") &&
        isPendingBetStatus("SETTLED_VOID_REFUND_PENDING"),
    ).toBe(true);
    expect(isPendingBetStatus("OPEN")).toBe(false);
    expect(isPendingBetStatus("SETTLED_WON")).toBe(false);

    expect(describeFailureCode("SELF_EXCLUDED")).toMatch(/self-exclusion/i);
    expect(describeFailureCode("INSUFFICIENT_FUNDS")).toMatch(/not enough PLAY credits/i);
    expect(describeFailureCode("WAGER_REJECTED")).toMatch(/rejected/i);
    expect(describeFailureCode("SERVICE_UNAVAILABLE")).toMatch(/temporarily unavailable/i);
    expect(describeFailureCode("WAGER_NOT_COMMITTED")).toMatch(/did not commit/i);
    expect(describeFailureCode("OTHER")).toBe("No bet was accepted.");
    expect(describeFailureCode(undefined)).toBe("No bet was accepted.");

    const failed = { status: "FAILED", failureCode: "WAGER_NOT_COMMITTED" } as BetResponse;
    expect(statusSummary(failed)).toMatch(/did not commit/);
    const won = { status: "SETTLED_WON" } as BetResponse;
    expect(statusSummary(won)).toBe(BET_STATUS_META.SETTLED_WON.summary);
  });

  it("maps placement errors to honest, safe copy and idempotency-retention rules", () => {
    const fieldError = [{ field: "stake", message: "bad" }];
    const cases: Array<[ApiError, Partial<ReturnType<typeof describePlacementError>>]> = [
      [
        new ApiError(0, "NETWORK_ERROR"),
        { tone: "warning", keepIdempotencyKey: true, message: expect.stringMatching(/connection/) },
      ],
      [
        new ApiError(400, "VALIDATION_ERROR", fieldError),
        { tone: "danger", keepIdempotencyKey: false, stakeError: expect.stringMatching(/0\.01/) },
      ],
      [
        new ApiError(400, "VALIDATION_ERROR"),
        { tone: "danger", message: "Please check your bet details and try again." },
      ],
      [
        new ApiError(401, "UNAUTHORIZED"),
        { tone: "warning", keepIdempotencyKey: false, message: expect.stringMatching(/session/) },
      ],
      [
        new ApiError(403, "SELF_EXCLUDED"),
        { tone: "danger", message: expect.stringMatching(/self-exclusion/i) },
      ],
      [
        new ApiError(404, "SELECTION_NOT_FOUND"),
        { tone: "danger", message: expect.stringMatching(/no longer available/) },
      ],
      [
        new ApiError(409, "MATCH_QUARANTINED"),
        { message: expect.stringMatching(/temporarily unavailable/) },
      ],
      [new ApiError(409, "RESULT_CLOSED"), { message: expect.stringMatching(/closed/) }],
      [new ApiError(409, "ODDS_SUSPENDED"), { message: expect.stringMatching(/suspended/) }],
      [new ApiError(409, "ODDS_EXPIRED"), { message: expect.stringMatching(/expired/) }],
      [new ApiError(409, "ODDS_MISMATCH"), { message: expect.stringMatching(/odds changed/) }],
      [
        new ApiError(409, "IDEMPOTENCY_KEY_CONFLICT"),
        { message: expect.stringMatching(/conflicted/) },
      ],
      [new ApiError(409, "UNKNOWN"), { message: expect.stringMatching(/market state/) }],
      [
        new ApiError(422, "INSUFFICIENT_FUNDS"),
        { tone: "danger", stakeError: expect.stringMatching(/Not enough PLAY credits/) },
      ],
      [new ApiError(422, "WAGER_REJECTED"), { message: expect.stringMatching(/rejected/) }],
      [new ApiError(422, "OTHER"), { message: expect.stringMatching(/could not be processed/) }],
      [
        new ApiError(429, "RATE_LIMIT_EXCEEDED", [], 7),
        { tone: "warning", keepIdempotencyKey: true, cooldownSeconds: 7 },
      ],
      [
        new ApiError(503, "SERVICE_UNAVAILABLE"),
        {
          tone: "warning",
          keepIdempotencyKey: true,
          message: expect.stringMatching(/no bet was accepted/i),
        },
      ],
      [
        new ApiError(500, "UNKNOWN"),
        {
          tone: "warning",
          keepIdempotencyKey: true,
          message: expect.stringMatching(/unexpected error/),
        },
      ],
      [
        new ApiError(418, "OTHER"),
        {
          tone: "warning",
          keepIdempotencyKey: false,
          message: expect.stringMatching(/couldn't place/),
        },
      ],
    ];
    for (const [error, expected] of cases) {
      expect(describePlacementError(error)).toEqual(expect.objectContaining(expected));
    }
  });
});
