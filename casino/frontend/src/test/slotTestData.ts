export const slotConfig = {
  gameId: "classic-3reel",
  displayName: "Classic 3-Reel",
  costInCredits: 5,
  gridDimensions: { reelCount: 3, reelHeights: [3, 3, 3] },
  paylines: [
    { paylineId: "line-1", rows: [1, 1, 1] },
    { paylineId: "line-2", rows: [0, 0, 0] },
  ],
  symbols: [
    { id: "LEMON", label: "Lemon" },
    { id: "CHERRY", label: "Cherry" },
  ],
  coinValuesMinorUnits: [10, 20, 50],
  defaultCoinValueMinorUnits: 20,
  mathVersion: "1.0.0",
  mechanicType: "FIXED_PAYLINES",
  targetRtpBps: 9600,
  maxWinMultiplier: 100,
  paytable: [{ symbolId: "CHERRY", matchCount: 3, scope: "PAYLINE" as const, payInCredits: 10 }],
};
