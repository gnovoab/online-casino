package com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience;

import org.jspecify.annotations.Nullable;

/** Retry policy input for one wallet HTTP attempt (result-based Resilience4j Retry predicate). */
public interface RetryableAttempt {

  boolean retryable();

  @Nullable Integer retryAfterSeconds();
}
