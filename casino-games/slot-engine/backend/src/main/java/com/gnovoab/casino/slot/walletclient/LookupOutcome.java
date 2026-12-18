package com.gnovoab.casino.slot.walletclient;

/** Classified result of the read-only {@code wallet-lookup} reconciliation call. */
public sealed interface LookupOutcome
    permits LookupOutcome.Found,
        LookupOutcome.NotFound,
        LookupOutcome.Mismatch,
        LookupOutcome.TransientFailure,
        LookupOutcome.Unavailable {
  /** Verified 200 matching amount/game/type/reference; exact casino {@code balanceAfter}. */
  record Found(long balanceAfterMinorUnits) implements LookupOutcome {}

  record NotFound() implements LookupOutcome {
    public static final NotFound INSTANCE = new NotFound();
  }

  record Mismatch() implements LookupOutcome {
    public static final Mismatch INSTANCE = new Mismatch();
  }

  record TransientFailure() implements LookupOutcome {
    public static final TransientFailure INSTANCE = new TransientFailure();
  }

  record Unavailable() implements LookupOutcome {
    public static final Unavailable INSTANCE = new Unavailable();
  }
}
