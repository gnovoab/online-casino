import type { TransactionPageResponse, TransactionType, WalletResponse } from "../../api/client";

export const AMOUNT_HINT = "1.00 to 10,000.00 PLAY, up to 2 decimal places";
export const PAGE_SIZE = 20;
export const PLAY_FORMATTER = new Intl.NumberFormat("en-GB", {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
});

export function formatPlay(value: number): string {
  return `${PLAY_FORMATTER.format(value)} PLAY`;
}

const LOCAL_TIME_FORMATTER = new Intl.DateTimeFormat("en-GB", {
  dateStyle: "medium",
  timeStyle: "short",
});
const UTC_TIME_FORMATTER = new Intl.DateTimeFormat("en-GB", {
  dateStyle: "medium",
  timeStyle: "short",
  timeZone: "UTC",
});

function toDate(iso: string): Date | null {
  const date = new Date(iso);
  return Number.isNaN(date.getTime()) ? null : date;
}

/** Localized timestamp for display; UTC is exposed separately as a tooltip. */
export function formatLocalTime(iso: string): string {
  const date = toDate(iso);
  return date ? LOCAL_TIME_FORMATTER.format(date) : iso;
}

/** Authoritative UTC timestamp (table dates and updatedAt tooltip). */
export function formatUtcTime(iso: string): string {
  const date = toDate(iso);
  return date ? `${UTC_TIME_FORMATTER.format(date)} UTC` : iso;
}

/** Treats a `datetime-local` value as UTC (filter inputs are labelled UTC). */
export function datetimeLocalToUtcIso(value: string): string | null {
  const match = /^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2})(?::(\d{2}))?$/.exec(value);
  if (!match) return null;
  const normalized = match[2] ? value : `${value}:00`;
  return Number.isNaN(Date.parse(`${normalized}Z`)) ? null : `${normalized}Z`;
}

export function validateAmount(raw: string): { value: number | null; error: string | null } {
  const trimmed = raw.trim();
  if (!trimmed) return { value: null, error: "Enter an amount in PLAY credits." };
  if (!/^\d+(?:\.\d+)?$/.test(trimmed))
    return { value: null, error: "Enter an amount using numbers, e.g. 25.00." };
  if ((trimmed.split(".")[1]?.length ?? 0) > 2)
    return { value: null, error: "Amount can have at most 2 decimal places." };
  const value = Number(trimmed);
  if (!Number.isFinite(value) || value < 1 || value > 10_000)
    return { value: null, error: "Amount must be between 1.00 and 10,000.00 PLAY." };
  return { value, error: null };
}

export function isWalletResponse(value: unknown): value is WalletResponse {
  if (typeof value !== "object" || value === null) return false;
  const wallet = value as Partial<WalletResponse>;
  return (
    typeof wallet.balance === "number" &&
    Number.isFinite(wallet.balance) &&
    wallet.currency === "PLAY" &&
    typeof wallet.updatedAt === "string"
  );
}

export function isTransactionPage(value: unknown): value is TransactionPageResponse {
  if (typeof value !== "object" || value === null) return false;
  const page = value as Partial<TransactionPageResponse>;
  return (
    Array.isArray(page.items) &&
    typeof page.page === "number" &&
    typeof page.totalItems === "number" &&
    typeof page.totalPages === "number"
  );
}

/** Badge tones for ledger types; text in the badge always carries the meaning. */
export const TRANSACTION_BADGE: Record<TransactionType, string> = {
  DEPOSIT: "badge badge-success",
  WITHDRAWAL: "badge badge-danger",
  WAGER: "badge",
  PAYOUT: "badge",
  REFUND: "badge",
};
