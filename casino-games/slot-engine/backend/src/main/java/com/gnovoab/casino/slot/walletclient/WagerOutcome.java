package com.gnovoab.casino.slot.walletclient;

/**
 * Classified result of the {@code wallet-wager} retry chain. The real HTTP client (#114) computes
 * the sticky {@code possiblyCommitted} classification; the round saga only maps these outcomes to
 * persisted state.
 */
public sealed interface WagerOutcome
    permits WagerOutcome.Confirmed,
        WagerOutcome.PreCommitRejected,
        WagerOutcome.Ambiguous,
        WagerOutcome.LeaseLost {

  /** Casino confirmed the wager; {@code balanceAfterMinorUnits} is casino's exact balanceAfter. */
  record Confirmed(long balanceAfterMinorUnits) implements WagerOutcome {}

  /** Every attempt was a verified pre-commit rejection or provably never sent. */
  record PreCommitRejected(PreCommitFailure failure) implements WagerOutcome {}

  /** At least one attempt was ambiguous (or retries exhausted ambiguously). */
  record Ambiguous() implements WagerOutcome {
    public static final Ambiguous INSTANCE = new Ambiguous();
  }

  /** Pre-attempt lease fence denied; nothing was sent and persisted state must be re-read. */
  record LeaseLost() implements WagerOutcome {
    public static final LeaseLost INSTANCE = new LeaseLost();
  }

  /** Non-leaking client-facing classification of a verified pre-commit rejection. */
  enum PreCommitFailure {
    SELF_EXCLUDED,
    INSUFFICIENT_FUNDS,
    OTHER
  }
}
