package com.gnovoab.virtualsports.football.sportsbook.walletclient;

import org.jspecify.annotations.Nullable;

/** Typed outcome of the read-only ADR-006 ledger-entries lookup. */
public sealed interface LookupOutcome
    permits LookupOutcome.Found,
        LookupOutcome.NotFound,
        LookupOutcome.Retryable,
        LookupOutcome.Rejected {

  record Found(LookupEntry entry) implements LookupOutcome {}

  /** 404 LEDGER_ENTRY_NOT_FOUND confirmed absent. */
  record NotFound() implements LookupOutcome {}

  record Retryable(@Nullable String errorCode, @Nullable Integer retryAfterSeconds)
      implements LookupOutcome {}

  record Rejected(int httpStatus, String errorCode) implements LookupOutcome {}
}
