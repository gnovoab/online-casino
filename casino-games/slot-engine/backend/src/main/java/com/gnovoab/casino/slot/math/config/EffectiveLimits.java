package com.gnovoab.casino.slot.math.config;

/**
 * Effective ADR-006 wager/payout ceilings in minor units. The global ceilings are owned by casino
 * (10,000.00 PLAY wager / 1,000,000.00 PLAY payout); a slot-engine deployment may configure tighter
 * per-service caps because it cannot query casino at runtime (TENSION T-6).
 */
public record EffectiveLimits(long maxWagerAmountMinorUnits, long maxPayoutAmountMinorUnits) {

  public static final long ADR_GLOBAL_MAX_WAGER_MINOR_UNITS = 1_000_000L;
  public static final long ADR_GLOBAL_MAX_PAYOUT_MINOR_UNITS = 100_000_000L;
  public static final long MIN_BET_MINOR_UNITS = 1L;

  public EffectiveLimits {
    if (maxWagerAmountMinorUnits < MIN_BET_MINOR_UNITS
        || maxWagerAmountMinorUnits > ADR_GLOBAL_MAX_WAGER_MINOR_UNITS) {
      throw new IllegalArgumentException(
          "effective max wager minor units must be within [1, "
              + ADR_GLOBAL_MAX_WAGER_MINOR_UNITS
              + "]");
    }
    if (maxPayoutAmountMinorUnits < maxWagerAmountMinorUnits
        || maxPayoutAmountMinorUnits > ADR_GLOBAL_MAX_PAYOUT_MINOR_UNITS) {
      throw new IllegalArgumentException(
          "effective max payout minor units must be within [max wager, "
              + ADR_GLOBAL_MAX_PAYOUT_MINOR_UNITS
              + "]");
    }
  }

  public static EffectiveLimits adrDefaults() {
    return new EffectiveLimits(ADR_GLOBAL_MAX_WAGER_MINOR_UNITS, ADR_GLOBAL_MAX_PAYOUT_MINOR_UNITS);
  }
}
