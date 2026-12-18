package com.gnovoab.casino.slot.walletclient;

/** Classified result of the {@code wallet-payout} attempt. */
public sealed interface PayoutOutcome
    permits PayoutOutcome.Confirmed, PayoutOutcome.TransientFailure, PayoutOutcome.NonRetryable {

  /** Casino confirmed the payout; {@code balanceAfterMinorUnits} is casino's exact balanceAfter. */
  record Confirmed(long balanceAfterMinorUnits) implements PayoutOutcome {}

  /** Transient failure/timeout/circuit-open; round stays {@code PAYOUT_PENDING}. */
  record TransientFailure() implements PayoutOutcome {
    public static final TransientFailure INSTANCE = new TransientFailure();
  }

  /** Verified non-retryable rejection; round escalates to {@code RECONCILIATION_REQUIRED}. */
  record NonRetryable() implements PayoutOutcome {
    public static final NonRetryable INSTANCE = new NonRetryable();
  }
}
