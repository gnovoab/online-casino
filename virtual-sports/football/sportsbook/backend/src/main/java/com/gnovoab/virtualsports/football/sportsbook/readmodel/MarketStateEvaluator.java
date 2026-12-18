package com.gnovoab.virtualsports.football.sportsbook.readmodel;

import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * Single ordered fail-closed decision function implementing the Slice 1 precedence lattice:
 * Quarantined > RESULT closed > ODDS suspended/closed > TTL expired (now > validUntil; clock ==
 * validUntil is OPEN) > OPEN. Missing state is represented by the caller as suspended/expired,
 * never OPEN.
 */
@Component
public class MarketStateEvaluator {

  public MarketState evaluate(
      boolean quarantined,
      boolean resultRecorded,
      SelectionStatus status,
      Instant validUntil,
      Instant now) {
    if (quarantined) {
      return MarketState.QUARANTINED;
    }
    if (resultRecorded) {
      return MarketState.RESULT_CLOSED;
    }
    if (status != SelectionStatus.OPEN) {
      return MarketState.ODDS_SUSPENDED;
    }
    if (now.isAfter(validUntil)) {
      return MarketState.TTL_EXPIRED;
    }
    return MarketState.OPEN;
  }
}
