import { describe, expect, it } from "vitest";
import {
  TRANSACTION_BADGE,
  datetimeLocalToUtcIso,
  formatLocalTime,
  formatPlay,
  formatUtcTime,
  isTransactionPage,
  isWalletResponse,
  validateAmount,
} from "./wallet";

describe("wallet helpers", () => {
  it("validates amounts against the 1.00–10,000.00 two-decimal contract", () => {
    expect(validateAmount("")).toEqual({
      value: null,
      error: "Enter an amount in PLAY credits.",
    });
    for (const raw of ["abc", "-5.00", "1e3", ".50"]) {
      expect(validateAmount(raw)).toEqual({
        value: null,
        error: "Enter an amount using numbers, e.g. 25.00.",
      });
    }
    for (const raw of ["10.999", "0.001"]) {
      expect(validateAmount(raw)).toEqual({
        value: null,
        error: "Amount can have at most 2 decimal places.",
      });
    }
    for (const raw of ["0.00", "0", "10000.01"]) {
      expect(validateAmount(raw)).toEqual({
        value: null,
        error: "Amount must be between 1.00 and 10,000.00 PLAY.",
      });
    }
    expect(validateAmount("1.00")).toEqual({ value: 1, error: null });
    expect(validateAmount(" 250.5 ")).toEqual({ value: 250.5, error: null });
    expect(validateAmount("10000")).toEqual({ value: 10000, error: null });
  });

  it("formats PLAY amounts with two decimals and grouping", () => {
    expect(formatPlay(250)).toBe("250.00 PLAY");
    expect(formatPlay(1250.5)).toBe("1,250.50 PLAY");
  });

  it("formats UTC and localized timestamps, preserving invalid input", () => {
    expect(formatUtcTime("2026-12-11T10:20:00Z")).toBe("11 Dec 2026, 10:20 UTC");
    expect(formatUtcTime("not-a-date")).toBe("not-a-date");
    expect(formatLocalTime("not-a-date")).toBe("not-a-date");
    expect(formatLocalTime("2026-12-11T10:20:00Z")).toMatch(/2026/);
  });

  it("converts UTC-labelled datetime-local values into ISO UTC timestamps", () => {
    expect(datetimeLocalToUtcIso("2026-12-11T10:20")).toBe("2026-12-11T10:20:00Z");
    expect(datetimeLocalToUtcIso("2026-12-11T10:20:30")).toBe("2026-12-11T10:20:30Z");
    expect(datetimeLocalToUtcIso("2026-13-01T10:20")).toBeNull();
    expect(datetimeLocalToUtcIso("2026-12-11")).toBeNull();
    expect(datetimeLocalToUtcIso("not-a-date")).toBeNull();
  });

  it("guards wallet and transaction-page response shapes", () => {
    const wallet = {
      walletId: "w-1",
      playerId: "p-1",
      balance: 250,
      currency: "PLAY",
      updatedAt: "2026-12-11T10:20:00Z",
    };
    expect(isWalletResponse(wallet)).toBe(true);
    expect(isWalletResponse(null)).toBe(false);
    expect(isWalletResponse({ ...wallet, balance: Number.NaN })).toBe(false);
    expect(isWalletResponse({ ...wallet, currency: "USD" })).toBe(false);
    expect(isWalletResponse({ ...wallet, updatedAt: undefined })).toBe(false);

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
