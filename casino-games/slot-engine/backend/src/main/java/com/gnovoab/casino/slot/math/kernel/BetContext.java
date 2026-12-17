package com.gnovoab.casino.slot.math.kernel;

/** Per-spin wager context; costInCredits is read from the Math Pack. */
public record BetContext(long coinValueMinorUnits) {}
