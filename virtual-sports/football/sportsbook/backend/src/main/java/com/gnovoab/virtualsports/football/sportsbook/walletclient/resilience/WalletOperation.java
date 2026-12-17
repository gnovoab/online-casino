package com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience;

/** Separate per-operation wallet resilience policy identities (ADR-006 §5 / ADR-007). */
public enum WalletOperation {
  WAGER("wallet-wager"),
  PAYOUT("wallet-payout"),
  REFUND("wallet-refund"),
  LOOKUP("wallet-lookup");

  private final String policyName;

  WalletOperation(String policyName) {
    this.policyName = policyName;
  }

  public String policyName() {
    return policyName;
  }
}
