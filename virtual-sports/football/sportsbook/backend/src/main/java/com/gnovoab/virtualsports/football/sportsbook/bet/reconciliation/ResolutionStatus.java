package com.gnovoab.virtualsports.football.sportsbook.bet.reconciliation;

/** Result of one reconciliation resolution transaction. */
public enum ResolutionStatus {
  OPEN,
  REJECTED_REFUND_PENDING,
  FAILED,
  RESCHEDULED,
  NOOP
}
