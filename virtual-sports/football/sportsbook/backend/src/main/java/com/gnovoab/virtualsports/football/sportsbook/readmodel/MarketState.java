package com.gnovoab.virtualsports.football.sportsbook.readmodel;

/**
 * Fail-closed market-state precedence lattice rungs (Slice 1). Declaration order is precedence
 * order (earlier wins). Slice 2 backoffice-disable and HT/FT rungs slot in before QUARANTINED
 * without inverting this order.
 */
public enum MarketState {
  QUARANTINED,
  RESULT_CLOSED,
  ODDS_SUSPENDED,
  TTL_EXPIRED,
  OPEN;

  public EffectiveAvailability toAvailability() {
    return switch (this) {
      case QUARANTINED -> EffectiveAvailability.SUSPENDED;
      case RESULT_CLOSED -> EffectiveAvailability.CLOSED;
      case ODDS_SUSPENDED -> EffectiveAvailability.SUSPENDED;
      case TTL_EXPIRED -> EffectiveAvailability.EXPIRED;
      case OPEN -> EffectiveAvailability.OPEN;
    };
  }

  public boolean isBettable() {
    return this == OPEN;
  }
}
