package com.gnovoab.casino.slot.round;

import java.util.EnumSet;
import java.util.Set;

/** Persisted Slice 1 round lifecycle state (exactly six states, ADR-SL-03). */
public enum RoundStatus {
  INITIATED,
  WAGER_UNKNOWN,
  PAYOUT_PENDING,
  SETTLED,
  FAILED,
  RECONCILIATION_REQUIRED;

  /** Positive allowlist of states that hold the per-(player, game) active-round lock. */
  public static final Set<RoundStatus> ACTIVE_STATES =
      Set.copyOf(EnumSet.of(INITIATED, WAGER_UNKNOWN, PAYOUT_PENDING));

  public boolean isActive() {
    return ACTIVE_STATES.contains(this);
  }
}
