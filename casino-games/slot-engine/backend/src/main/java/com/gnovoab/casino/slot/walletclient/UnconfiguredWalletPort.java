package com.gnovoab.casino.slot.walletclient;

/**
 * Fail-closed Slice 1 placeholder bean used until WI-SE-009 (#114) wires the real casino wallet
 * client. It never fabricates a confirmed debit or balance: a wager is classified as a verified
 * pre-commit rejection ({@code OTHER}) so a new round persists {@code FAILED} with terminal
 * non-leaking {@code 503 WAGER_NOT_COMMITTED} and zero balance change. Tests replace this bean with
 * a controllable fake {@link WalletPort}.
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
}
