import { describe, expect, it } from "vitest";
import {
  TRANSACTION_BADGE,
  datetimeLocalToUtcIso,
  formatPlay,
  formatUtcTime,
  isTransactionPage,
} from "./walletHistory";

describe("wallet history helpers", () => {
  it("formats PLAY amounts and UTC timestamps, preserving invalid input", () => {
    expect(formatPlay(250)).toBe("250.00 PLAY");
    expect(formatPlay(1250.5)).toBe("1,250.50 PLAY");
    expect(formatUtcTime("2026-12-11T10:20:00Z")).toBe("11 Dec 2026, 10:20 UTC");
    expect(formatUtcTime("not-a-date")).toBe("not-a-date");
  });

  it("converts UTC-labelled datetime-local values into ISO UTC timestamps", () => {
    expect(datetimeLocalToUtcIso("2026-12-11T10:20")).toBe("2026-12-11T10:20:00Z");
    expect(datetimeLocalToUtcIso("2026-12-11T10:20:30")).toBe("2026-12-11T10:20:30Z");
    expect(datetimeLocalToUtcIso("2026-13-01T10:20")).toBeNull();
    expect(datetimeLocalToUtcIso("2026-12-11")).toBeNull();
    expect(datetimeLocalToUtcIso("not-a-date")).toBeNull();
  });

  it("guards transaction-page response shapes", () => {
    const page = { items: [], page: 0, pageSize: 20, totalItems: 0, totalPages: 0 };
    expect(isTransactionPage(page)).toBe(true);
    expect(isTransactionPage(null)).toBe(false);
    expect(isTransactionPage({ ...page, items: "nope" })).toBe(false);
    expect(isTransactionPage({ ...page, page: "0" })).toBe(false);
  });

  it("maps transaction types to readable badge tones", () => {
    expect(TRANSACTION_BADGE.DEPOSIT).toBe("badge badge-success");
    expect(TRANSACTION_BADGE.WITHDRAWAL).toBe("badge badge-danger");
    expect(TRANSACTION_BADGE.WAGER).toBe("badge");
  });
});
