package com.gnovoab.virtualsports.football.sportsbook.settlement;

/** settlement_outbox lifecycle status. */
public enum OutboxStatus {
  PENDING,
  IN_FLIGHT,
  DONE,
  RECONCILIATION_REQUIRED
}
