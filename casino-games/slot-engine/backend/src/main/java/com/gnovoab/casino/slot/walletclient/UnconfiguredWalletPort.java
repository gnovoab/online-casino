package com.gnovoab.casino.slot.walletclient;

/**
 * Fail-closed fallback when {@code slot.wallet.enabled=false} (default) or rolled back: WAGER is a
 * verified pre-commit rejection, PAYOUT non-retryable, and lookup transient/unresolved; never
 * fabricates a debit, credit, or balance.
 */
public final class UnconfiguredWalletPort implements WalletPort {

  @Override
  public WagerOutcome wager(WagerCommand command, WagerAttemptGuard beforeAttempt) {
    if (!beforeAttempt.allowAttempt()) {
      return WagerOutcome.LeaseLost.INSTANCE;
    }
    return new WagerOutcome.PreCommitRejected(WagerOutcome.PreCommitFailure.OTHER);
  }

  @Override
  public PayoutOutcome payout(PayoutCommand command) {
    return PayoutOutcome.NonRetryable.INSTANCE;
  }

  @Override
  public LookupOutcome lookupWager(WagerLookupCommand command) {
    return LookupOutcome.TransientFailure.INSTANCE;
  }
}
