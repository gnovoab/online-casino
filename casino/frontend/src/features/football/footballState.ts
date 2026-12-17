import { ApiError } from "../../api/client";
import type { AvailabilityStatus, BetResponse, BetStatus } from "../../api/football";

export type Tone = "info" | "success" | "warning" | "danger";

export const BET_STATUS_META: Record<BetStatus, { label: string; tone: Tone; summary: string }> = {
  PENDING_WAGER: {
    label: "Pending wager",
    tone: "warning",
    summary: "Bet not accepted yet — your wager is still in progress.",
  },
  WAGER_UNKNOWN: {
    label: "Wager unknown",
    tone: "warning",
    summary:
      "Bet not accepted yet — the wallet outcome is ambiguous and is being reconciled automatically. Do not assume your balance changed or that the bet was accepted.",
  },
  OPEN: {
    label: "Open",
    tone: "success",
    summary: "Accepted and open — awaiting settlement.",
  },
  FAILED: { label: "Failed", tone: "danger", summary: "No bet was accepted." },
  REJECTED_REFUND_PENDING: {
    label: "Refund pending",
    tone: "warning",
    summary:
      "Bet not accepted — the market changed after your wager was debited; your stake is being returned by refund.",
  },
  REJECTED_REFUNDED: {
    label: "Refunded",
    tone: "info",
    summary: "Bet not accepted — your stake refund has completed.",
  },
  SETTLED_WIN_PAYOUT_PENDING: {
    label: "Won — payout pending",
    tone: "warning",
    summary: "Selection won; the payout is pending wallet settlement.",
  },
  SETTLED_WON: {
    label: "Won",
    tone: "success",
    summary: "Selection won; the payout has completed.",
  },
  SETTLED_LOST: {
    label: "Lost",
    tone: "danger",
    summary: "Selection lost; no payout is due and no further wallet movement occurs.",
  },
  SETTLED_VOID_REFUND_PENDING: {
    label: "Void — refund pending",
    tone: "warning",
    summary: "Selection was voided; your stake refund is pending wallet settlement.",
  },
  SETTLED_VOID: {
    label: "Void — refunded",
    tone: "info",
    summary: "Selection was voided; your stake refund has completed.",
  },
  RECONCILIATION_REQUIRED: {
    label: "Reconciliation required",
    tone: "danger",
    summary: "This bet requires manual reconciliation. No balance is assumed.",
  },
};

const PENDING_STATUSES = new Set<BetStatus>([
  "PENDING_WAGER",
  "WAGER_UNKNOWN",
  "REJECTED_REFUND_PENDING",
  "SETTLED_WIN_PAYOUT_PENDING",
  "SETTLED_VOID_REFUND_PENDING",
]);

export function isPendingBetStatus(status: BetStatus): boolean {
  return PENDING_STATUSES.has(status);
}

export function describeFailureCode(code: string | undefined): string {
  switch (code) {
    case "SELF_EXCLUDED":
      return "Access is blocked because an active self-exclusion applies to this account. No bet was accepted.";
    case "INSUFFICIENT_FUNDS":
      return "There were not enough PLAY credits for this stake. No bet was accepted.";
    case "WAGER_REJECTED":
      return "The wager was rejected. No bet was accepted.";
    case "SERVICE_UNAVAILABLE":
      return "The wallet service was temporarily unavailable. No bet was accepted.";
    case "WAGER_NOT_COMMITTED":
      return "The earlier wager did not commit. No bet was accepted.";
    default:
      return "No bet was accepted.";
  }
}

export function statusSummary(bet: BetResponse): string {
  return bet.status === "FAILED"
    ? describeFailureCode(bet.failureCode)
    : BET_STATUS_META[bet.status].summary;
}

export function availabilityLabel(status: AvailabilityStatus): string {
  switch (status) {
    case "OPEN":
      return "Open";
    case "SUSPENDED":
      return "Suspended — unavailable";
    case "EXPIRED":
      return "Expired — unavailable";
    case "CLOSED":
      return "Closed — no bets";
  }
}

export function selectionLabel(code: string): string {
  switch (code) {
    case "HOME":
      return "Home";
    case "DRAW":
      return "Draw";
    case "AWAY":
      return "Away";
    default:
      return code;
  }
}

export function validateStake(raw: string): { value: number | null; error: string | null } {
  const trimmed = raw.trim();
  if (!trimmed) return { value: null, error: "Enter a stake in PLAY credits." };
  if (!/^\d+(?:\.\d{1,2})?$/.test(trimmed))
    return { value: null, error: "Enter a stake using numbers with up to 2 decimal places." };
  const value = Number(trimmed);
  if (!Number.isFinite(value) || value < 0.01 || value > 10_000)
    return { value: null, error: "Stake must be between 0.01 and 10,000.00 PLAY credits." };
  return { value, error: null };
}

const PLAY_FORMATTER = new Intl.NumberFormat("en-GB", {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
});

export function formatPlay(value: number): string {
  return `${PLAY_FORMATTER.format(value)} PLAY`;
}

const DATE_FORMATTER = new Intl.DateTimeFormat("en-GB", {
  dateStyle: "medium",
  timeStyle: "short",
  timeZone: "UTC",
});

export function formatInstant(iso: string): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return `${DATE_FORMATTER.format(date)} UTC`;
}

export interface PlacementProblem {
  tone: "warning" | "danger";
  message: string;
  stakeError?: string;
  keepIdempotencyKey: boolean;
  cooldownSeconds?: number;
}

const conflictMessages: Record<string, string> = {
  MATCH_QUARANTINED: "Betting on this match is temporarily unavailable. No bet was accepted.",
  RESULT_CLOSED: "This selection is closed and can no longer accept bets.",
  ODDS_SUSPENDED: "This selection is suspended and cannot accept bets right now.",
  ODDS_EXPIRED: "These odds have expired. Refresh the fixtures to see current odds.",
  ODDS_MISMATCH:
    "The odds changed before your bet was submitted. Refresh the fixtures and review the new odds.",
  IDEMPOTENCY_KEY_CONFLICT:
    "This request conflicted with an earlier bet submission. Review your bet history before trying again.",
};

export function describePlacementError(err: ApiError): PlacementProblem {
  const keepIdempotencyKey = err.status === 0 || err.status === 429 || err.status >= 500;
  const danger =
    err.status === 400 ||
    err.status === 403 ||
    err.status === 404 ||
    err.status === 409 ||
    err.status === 422;
  const tone: PlacementProblem["tone"] = danger ? "danger" : "warning";
  if (err.status === 0)
    return {
      tone,
      keepIdempotencyKey,
      message:
        "We couldn't confirm whether your bet was submitted because of a connection problem. Retry safely — the same request key is reused so no duplicate bet is placed.",
    };
  if (err.status === 400) {
    const stakeInvalid = err.fieldErrors.some((field) => field.field === "stake");
    return {
      tone,
      keepIdempotencyKey,
      message: stakeInvalid
        ? "Please correct the highlighted stake and try again."
        : "Please check your bet details and try again.",
      ...(stakeInvalid
        ? {
            stakeError:
              "Enter a stake between 0.01 and 10,000.00 PLAY credits with up to 2 decimal places.",
          }
        : {}),
    };
  }
  if (err.status === 401)
    return {
      tone: "warning",
      keepIdempotencyKey: false,
      message: "Your session has expired. Please sign in again.",
    };
  if (err.status === 403)
    return {
      tone,
      keepIdempotencyKey,
      message:
        "Access is blocked because an active self-exclusion or GAMSTOP exclusion applies to this account.",
    };
  if (err.status === 404)
    return {
      tone,
      keepIdempotencyKey,
      message:
        "That selection is no longer available. Refresh the fixtures and choose another open selection.",
    };
  if (err.status === 409)
    return {
      tone,
      keepIdempotencyKey,
      message:
        conflictMessages[err.errorCode] ??
        "This bet conflicted with the current market state. Refresh the fixtures and try again.",
    };
  if (err.status === 422) {
    if (err.errorCode === "INSUFFICIENT_FUNDS")
      return {
        tone,
        keepIdempotencyKey,
        message: "Not enough PLAY credits for this stake. No bet was accepted.",
        stakeError: "Not enough PLAY credits for this stake.",
      };
    if (err.errorCode === "WAGER_REJECTED")
      return {
        tone,
        keepIdempotencyKey,
        message: "The wager was rejected. No bet was accepted.",
      };
    return {
      tone,
      keepIdempotencyKey,
      message: "The bet could not be processed. No bet was accepted.",
    };
  }
  if (err.status === 429)
    return {
      tone,
      keepIdempotencyKey,
      cooldownSeconds: err.retryAfterSeconds,
      message: "Too many requests. Please wait a moment before trying again.",
    };
  if (err.status === 503)
    return {
      tone,
      keepIdempotencyKey,
      message:
        "The sportsbook is temporarily unavailable and no bet was accepted. Please try again shortly — the same request key is reused.",
    };
  if (err.status >= 500)
    return {
      tone,
      keepIdempotencyKey,
      message:
        "The sportsbook returned an unexpected error and your bet was not accepted. Retry safely — the same request key is reused.",
    };
  return {
    tone,
    keepIdempotencyKey,
    message: "We couldn't place this bet. Please review your selection and try again.",
  };
}
