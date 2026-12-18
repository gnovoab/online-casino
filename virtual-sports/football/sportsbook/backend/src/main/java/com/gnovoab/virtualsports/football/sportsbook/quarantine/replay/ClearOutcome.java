package com.gnovoab.virtualsports.football.sportsbook.quarantine.replay;

/** Result of the final fenced unsuspend attempt for a replayed series. */
public enum ClearOutcome {
  CLEARED,
  PENDING_NEW_ROWS,
  LEASE_LOST
}
