package com.gnovoab.virtualsports.football.sportsbook.bet;

/** Honest persisted bet-saga state (all 12 Slice 1 states). */
public enum BetStatus {
  PENDING_WAGER,
  WAGER_UNKNOWN,
  OPEN,
  FAILED,
  REJECTED_REFUND_PENDING,
  REJECTED_REFUNDED,
  SETTLED_WIN_PAYOUT_PENDING,
  SETTLED_WON,
  SETTLED_LOST,
  SETTLED_VOID_REFUND_PENDING,
  SETTLED_VOID,
  RECONCILIATION_REQUIRED;

  public boolean isWinningSettlement() {
    return this == SETTLED_WIN_PAYOUT_PENDING || this == SETTLED_WON;
  }
}
