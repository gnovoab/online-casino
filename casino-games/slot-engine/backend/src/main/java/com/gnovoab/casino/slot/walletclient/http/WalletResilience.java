package com.gnovoab.casino.slot.walletclient.http;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The three independent Resilience4j policies required by ADR-SL-07 / ADR-006 §5: {@code
 * wallet-wager}, {@code wallet-payout}, {@code wallet-lookup}. Decorator order is CircuitBreaker
 * (outer) -> Retry -> Bulkhead -> timed HTTP call. Business 4xx responses never throw from the HTTP
 * attempt, so they are excluded from breaker failures; retries only see {@link
 * TransientAttemptException} and a {@code Retry-After} delay is clamped to the configured max
 * backoff and an absolute 30s ceiling.
 */
public final class WalletResilience {

  public static final String WAGER_INSTANCE = "wallet-wager";
  public static final String PAYOUT_INSTANCE = "wallet-payout";
  public static final String LOOKUP_INSTANCE = "wallet-lookup";

  public static final int DEFAULT_MAX_ATTEMPTS = 4;
  public static final int MIN_MAX_ATTEMPTS = 1;
  public static final int MAX_MAX_ATTEMPTS = 5;
  public static final int MIN_BULKHEAD_CONCURRENT_CALLS = 1;
  public static final int MAX_BULKHEAD_CONCURRENT_CALLS = 64;
  public static final Duration DEFAULT_BASE_BACKOFF = Duration.ofMillis(200);
  public static final Duration DEFAULT_MAX_BACKOFF = Duration.ofSeconds(2);
  public static final Duration MAX_BACKOFF_CAP = Duration.ofSeconds(30);
  public static final long MAX_RETRY_AFTER_MILLIS = 30_000L;

  private static final int WINDOW_SIZE = 20;
  private static final int MINIMUM_CALLS = 20;
  private static final float FAILURE_RATE_THRESHOLD = 50.0f;
  private static final Duration OPEN_STATE_WAIT = Duration.ofSeconds(30);
  private static final int HALF_OPEN_PERMITS = 3;
  private static final double BACKOFF_MULTIPLIER = 2.0;
  private static final double JITTER = 0.5;

  private final Instance wager;
  private final Instance payout;
  private final Instance lookup;

  public WalletResilience(
      int maxAttempts,
      Duration baseBackoff,
      Duration maxBackoff,
      int maxConcurrentCalls,
      Clock clock) {
    int validatedAttempts = requireMaxAttempts(maxAttempts);
    int validatedConcurrency = requireMaxConcurrentCalls(maxConcurrentCalls);
    Duration validatedBaseBackoff = Objects.requireNonNull(baseBackoff, "baseBackoff");
    Duration validatedMaxBackoff = Objects.requireNonNull(maxBackoff, "maxBackoff");
    requireBackoffBounds(validatedBaseBackoff, validatedMaxBackoff);
    Clock validatedClock = Objects.requireNonNull(clock, "clock");
    this.wager =
        createInstance(
            WAGER_INSTANCE,
            validatedAttempts,
            validatedBaseBackoff,
            validatedMaxBackoff,
            validatedConcurrency,
            validatedClock);
    this.payout =
        createInstance(
            PAYOUT_INSTANCE,
            validatedAttempts,
            validatedBaseBackoff,
            validatedMaxBackoff,
            validatedConcurrency,
            validatedClock);
    this.lookup =
        createInstance(
            LOOKUP_INSTANCE,
            validatedAttempts,
            validatedBaseBackoff,
            validatedMaxBackoff,
            validatedConcurrency,
            validatedClock);
  }

  public Instance wager() {
    return wager;
  }

  public Instance payout() {
    return payout;
  }

  public Instance lookup() {
    return lookup;
  }

  private static int requireMaxAttempts(int maxAttempts) {
    if (maxAttempts < MIN_MAX_ATTEMPTS || maxAttempts > MAX_MAX_ATTEMPTS) {
      throw new IllegalStateException(
          "slot.wallet.max-attempts must be between "
              + MIN_MAX_ATTEMPTS
              + " and "
              + MAX_MAX_ATTEMPTS);
    }
    return maxAttempts;
  }

  private static int requireMaxConcurrentCalls(int maxConcurrentCalls) {
    if (maxConcurrentCalls < MIN_BULKHEAD_CONCURRENT_CALLS
        || maxConcurrentCalls > MAX_BULKHEAD_CONCURRENT_CALLS) {
      throw new IllegalStateException(
          "slot.wallet bulkhead max-concurrent-calls must be between "
              + MIN_BULKHEAD_CONCURRENT_CALLS
              + " and "
              + MAX_BULKHEAD_CONCURRENT_CALLS);
    }
    return maxConcurrentCalls;
  }

  private static void requireBackoffBounds(Duration baseBackoff, Duration maxBackoff) {
    if (baseBackoff.isZero()
        || baseBackoff.isNegative()
        || maxBackoff.isZero()
        || maxBackoff.isNegative()
        || baseBackoff.compareTo(maxBackoff) > 0) {
      throw new IllegalStateException("slot.wallet retry backoff bounds are invalid");
    }
    if (maxBackoff.compareTo(MAX_BACKOFF_CAP) > 0) {
      throw new IllegalStateException(
          "slot.wallet retry max backoff must not exceed " + MAX_BACKOFF_CAP);
    }
    if (baseBackoff.toMillis() < 1 || maxBackoff.toMillis() < 1) {
      throw new IllegalStateException("slot.wallet retry backoff bounds must be >= 1ms");
    }
  }

  private static Instance createInstance(
      String name,
      int maxAttempts,
      Duration baseBackoff,
      Duration maxBackoff,
      int maxConcurrentCalls,
      Clock clock) {
    long maxRetryDelayMillis = Math.min(maxBackoff.toMillis(), MAX_RETRY_AFTER_MILLIS);
    CircuitBreakerConfig circuitConfig =
        CircuitBreakerConfig.custom()
            .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
            .slidingWindowSize(WINDOW_SIZE)
            .minimumNumberOfCalls(MINIMUM_CALLS)
            .failureRateThreshold(FAILURE_RATE_THRESHOLD)
            .waitDurationInOpenState(OPEN_STATE_WAIT)
            .permittedNumberOfCallsInHalfOpenState(HALF_OPEN_PERMITS)
            .recordException(WalletResilience::isBreakerFailure)
            .ignoreExceptions(
                GuardDeniedException.class,
                BulkheadFullException.class,
                CallNotPermittedException.class)
            .clock(clock)
            .build();
    IntervalFunction randomizedBackoff =
        IntervalFunction.ofExponentialRandomBackoff(
            baseBackoff, BACKOFF_MULTIPLIER, JITTER, maxBackoff);
    RetryConfig retryConfig =
        RetryConfig.custom()
            .maxAttempts(maxAttempts)
            .retryOnException(throwable -> throwable instanceof TransientAttemptException)
            .ignoreExceptions(
                GuardDeniedException.class,
                BulkheadFullException.class,
                CallNotPermittedException.class)
            .intervalBiFunction((attempt, either) -> {
              if (either != null
                  && either.isLeft()
                  && either.getLeft() instanceof TransientAttemptException transientFailure
                  && transientFailure.retryAfterMillis() > 0) {
                return Math.min(transientFailure.retryAfterMillis(), maxRetryDelayMillis);
              }
              return randomizedBackoff.apply(attempt);
            })
            .build();
    BulkheadConfig bulkheadConfig =
        BulkheadConfig.custom()
            .maxConcurrentCalls(maxConcurrentCalls)
            .maxWaitDuration(Duration.ZERO)
            .build();
    return new Instance(
        name,
        CircuitBreaker.of(name, circuitConfig),
        Retry.of(name, retryConfig),
        Bulkhead.of(name, bulkheadConfig));
  }

  private static boolean isBreakerFailure(Throwable throwable) {
    return throwable instanceof TransientAttemptException;
  }

  /** One named set of Resilience4j primitives. */
  public record Instance(
      String name, CircuitBreaker circuitBreaker, Retry retry, Bulkhead bulkhead) {}

  /** Thrown by an HTTP attempt to request a bounded retry with an optional Retry-After delay. */
  public static final class TransientAttemptException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final transient @Nullable Object attemptResult;
    private final long retryAfterMillis;

    public TransientAttemptException(@Nullable Object attemptResult, long retryAfterMillis) {
      super("transient wallet attempt", null, false, false);
      this.attemptResult = attemptResult;
      this.retryAfterMillis = retryAfterMillis;
    }

    public @Nullable Object attemptResult() {
      return attemptResult;
    }

    public long retryAfterMillis() {
      return retryAfterMillis;
    }
  }

  /** Thrown when the pre-attempt lease fence denies a send/retry (never retried). */
  public static final class GuardDeniedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public static GuardDeniedException wagerAttemptDenied() {
      return new GuardDeniedException();
    }

    private GuardDeniedException() {
      super("wager attempt guard denied", null, false, false);
    }
  }
}
