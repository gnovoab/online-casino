package com.gnovoab.virtualsports.football.sportsbook.settlement;

/** Settlement wallet operation (PAYOUT xor REFUND per bet). */
public enum OutboxOperation {
  PAYOUT,
  REFUND
}
