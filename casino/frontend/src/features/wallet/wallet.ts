import type { WalletResponse } from "../../api/client";

const PLAY_FORMATTER = new Intl.NumberFormat("en-GB", {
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

/** Authoritative UTC timestamp (updatedAt tooltip). */
export function formatUtcTime(iso: string): string {
  const date = toDate(iso);
  return date ? `${UTC_TIME_FORMATTER.format(date)} UTC` : iso;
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
