import { describe, expect, it } from "vitest";
import {
  formatLocalTime,
  formatPlay,
  formatUtcTime,
  isWalletResponse,
  validateAmount,
} from "./wallet";

describe("wallet helpers", () => {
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

  it("validates amounts against the 1.00-10,000.00 two-decimal contract", () => {
    const error = (raw: string) => validateAmount(raw).error;
    expect(error("")).toBe("Enter an amount in PLAY credits.");
    for (const raw of ["abc", "-5.00", "1e3", ".50"])
      expect(error(raw)).toBe("Enter an amount using numbers, e.g. 25.00.");
    for (const raw of ["10.999", "0.001"])
      expect(error(raw)).toBe("Amount can have at most 2 decimal places.");
    for (const raw of ["0.99", "0", "10000.01"])
      expect(error(raw)).toBe("Amount must be between 1.00 and 10,000.00 PLAY.");
    expect(validateAmount("1.00")).toEqual({ value: 1, error: null });
    expect(validateAmount(" 250.5 ")).toEqual({ value: 250.5, error: null });
    expect(validateAmount("10000")).toEqual({ value: 10000, error: null });
  });

  it("guards wallet response shapes", () => {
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
  });
});
