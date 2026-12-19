import type { TransactionPageResponse, TransactionType } from "../../api/client";

export const PAGE_SIZE = 20;

const PLAY_FORMATTER = new Intl.NumberFormat("en-GB", {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
});

export function formatPlay(value: number): string {
  return `${PLAY_FORMATTER.format(value)} PLAY`;
}

const UTC_TIME_FORMATTER = new Intl.DateTimeFormat("en-GB", {
  dateStyle: "medium",
  timeStyle: "short",
  timeZone: "UTC",
});

export function formatUtcTime(iso: string): string {
  const date = new Date(iso);
  return Number.isNaN(date.getTime()) ? iso : `${UTC_TIME_FORMATTER.format(date)} UTC`;
}

/** Treats a `datetime-local` value as UTC (filter inputs are labelled UTC). */
export function datetimeLocalToUtcIso(value: string): string | null {
  const match = /^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2})(?::(\d{2}))?$/.exec(value);
  if (!match) return null;
  const normalized = match[2] ? value : `${value}:00`;
  return Number.isNaN(Date.parse(`${normalized}Z`)) ? null : `${normalized}Z`;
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

export interface TransactionPageState {
  key: string;
  data: TransactionPageResponse | null;
  failed: boolean;
}

/** Badge tones for ledger types; text in the badge always carries the meaning. */
export const TRANSACTION_BADGE: Record<TransactionType, string> = {
  DEPOSIT: "badge badge-success",
  WITHDRAWAL: "badge badge-danger",
  WAGER: "badge",
  PAYOUT: "badge",
  REFUND: "badge",
};
