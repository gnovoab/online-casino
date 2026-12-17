package com.gnovoab.casino.slot.math.kernel;

import java.util.List;

/** Descriptor betting tiers and round win multiplier ceiling. */
public record BettingConfig(
    List<Long> coinValuesMinorUnits, long defaultCoinValueMinorUnits, long maxWinMultiplier) {
  public BettingConfig {
    coinValuesMinorUnits = List.copyOf(coinValuesMinorUnits);
  }
}
