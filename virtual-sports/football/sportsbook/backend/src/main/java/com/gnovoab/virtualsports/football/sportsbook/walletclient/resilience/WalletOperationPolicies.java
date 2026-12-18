package com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;

/** Independent Resilience4j circuit breaker, retry and bulkhead instances for one operation. */
public record WalletOperationPolicies(
    WalletOperation operation,
    String name,
    CircuitBreaker circuitBreaker,
    Retry retry,
    Bulkhead bulkhead) {}
