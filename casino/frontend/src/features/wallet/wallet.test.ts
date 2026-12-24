import { describe, expect, it } from "vitest";
import { formatLocalTime, formatPlay, formatUtcTime, isWalletResponse } from "./wallet";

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
