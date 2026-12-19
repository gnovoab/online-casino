import { describe, expect, it } from "vitest";
import { formatPlay, validateAmount } from "./walletForm";

describe("wallet form helpers", () => {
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
});
