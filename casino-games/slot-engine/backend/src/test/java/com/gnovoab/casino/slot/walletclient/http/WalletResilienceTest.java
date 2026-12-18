package com.gnovoab.casino.slot.walletclient.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.core.IntervalBiFunction;
import io.github.resilience4j.core.functions.Either;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("WalletResilience — named ADR-SL-07 Resilience4j policies")
class WalletResilienceTest {

  private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  private static WalletResilience resilience(
      int maxAttempts, Duration baseBackoff, Duration maxBackoff, int concurrency) {
    return new WalletResilience(maxAttempts, baseBackoff, maxBackoff, concurrency, CLOCK);
  }

  private static WalletResilience fastResilience(int maxAttempts, int concurrency) {
    return resilience(maxAttempts, Duration.ofMillis(1), Duration.ofMillis(2), concurrency);
  }

  private static long retryDelay(WalletResilience.Instance instance, int attempt, Throwable error) {
    IntervalBiFunction<Object> interval = instance.retry().getRetryConfig().getIntervalBiFunction();
    return interval.apply(attempt, Either.left(error));
  }

  @Test
  @DisplayName("Creates three distinct named instances with exact ADR-SL-07 settings")
  void namedInstancesAreSeparateAndConfigured() {
    WalletResilience resilience = resilience(4, Duration.ofMillis(200), Duration.ofSeconds(2), 8);
    WalletResilience.Instance wager = resilience.wager();
    WalletResilience.Instance payout = resilience.payout();
    WalletResilience.Instance lookup = resilience.lookup();

    assertThat(wager.name()).isEqualTo(WalletResilience.WAGER_INSTANCE);
    assertThat(payout.name()).isEqualTo(WalletResilience.PAYOUT_INSTANCE);
    assertThat(lookup.name()).isEqualTo(WalletResilience.LOOKUP_INSTANCE);
    assertThat(List.of(wager.name(), payout.name(), lookup.name()))
        .containsExactly("wallet-wager", "wallet-payout", "wallet-lookup");

    assertThat(wager.circuitBreaker()).isNotSameAs(payout.circuitBreaker());
    assertThat(wager.circuitBreaker()).isNotSameAs(lookup.circuitBreaker());
    assertThat(payout.circuitBreaker()).isNotSameAs(lookup.circuitBreaker());
    assertThat(wager.retry()).isNotSameAs(payout.retry());
    assertThat(wager.retry()).isNotSameAs(lookup.retry());
    assertThat(wager.bulkhead()).isNotSameAs(payout.bulkhead());
    assertThat(wager.bulkhead()).isNotSameAs(lookup.bulkhead());

    for (WalletResilience.Instance instance : List.of(wager, payout, lookup)) {
      assertThat(instance.circuitBreaker().getName()).isEqualTo(instance.name());
      assertThat(instance.retry().getName()).isEqualTo(instance.name());
      assertThat(instance.bulkhead().getName()).isEqualTo(instance.name());
      CircuitBreakerConfig circuit = instance.circuitBreaker().getCircuitBreakerConfig();
      assertThat(circuit.getSlidingWindowType())
          .isEqualTo(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED);
      assertThat(circuit.getSlidingWindowSize()).isEqualTo(20);
      assertThat(circuit.getMinimumNumberOfCalls()).isEqualTo(20);
      assertThat(circuit.getFailureRateThreshold()).isEqualTo(50.0f);
      assertThat(circuit.getWaitIntervalFunctionInOpenState().apply(1)).isEqualTo(30_000L);
      assertThat(circuit.getPermittedNumberOfCallsInHalfOpenState()).isEqualTo(3);
      assertThat(circuit.getClock()).isEqualTo(CLOCK);
      assertThat(circuit.getRecordExceptionPredicate())
          .accepts(new WalletResilience.TransientAttemptException("r", 0))
          .rejects(
              new IllegalStateException("non-transient"),
              WalletResilience.GuardDeniedException.wagerAttemptDenied());
      assertThat(circuit.getIgnoreExceptionPredicate())
          .accepts(
              WalletResilience.GuardDeniedException.wagerAttemptDenied(),
              BulkheadFullException.createBulkheadFullException(instance.bulkhead()),
              CallNotPermittedException.createCallNotPermittedException(instance.circuitBreaker()))
          .rejects(
              new WalletResilience.TransientAttemptException("r", 0),
              new IllegalStateException("non-transient"));

      RetryConfig retry = instance.retry().getRetryConfig();
      assertThat(retry.getMaxAttempts()).isEqualTo(4);
      assertThat(retry.getExceptionPredicate())
          .accepts(new WalletResilience.TransientAttemptException("r", 0))
          .rejects(
              new IllegalStateException("non-transient"),
              WalletResilience.GuardDeniedException.wagerAttemptDenied(),
              BulkheadFullException.createBulkheadFullException(instance.bulkhead()),
              CallNotPermittedException.createCallNotPermittedException(instance.circuitBreaker()));

      BulkheadConfig bulkhead = instance.bulkhead().getBulkheadConfig();
      assertThat(bulkhead.getMaxConcurrentCalls()).isEqualTo(8);
      assertThat(bulkhead.getMaxWaitDuration()).isEqualTo(Duration.ZERO);
    }
  }

  @Test
  @DisplayName("Defaults and config bounds enforce 1..5 attempts, 1..64 bulkhead, and call caps")
  void validatesConfigurationBounds() {
    assertThat(WalletResilience.DEFAULT_MAX_ATTEMPTS).isEqualTo(4);
    assertThat(WalletResilience.MIN_MAX_ATTEMPTS).isEqualTo(1);
    assertThat(WalletResilience.MAX_MAX_ATTEMPTS).isEqualTo(5);
    assertThat(WalletResilience.MIN_BULKHEAD_CONCURRENT_CALLS).isEqualTo(1);
    assertThat(WalletResilience.MAX_BULKHEAD_CONCURRENT_CALLS).isEqualTo(64);
    assertThat(WalletResilience.DEFAULT_BASE_BACKOFF).isEqualTo(Duration.ofMillis(200));
    assertThat(WalletResilience.DEFAULT_MAX_BACKOFF).isEqualTo(Duration.ofSeconds(2));
    assertThat(WalletResilience.MAX_BACKOFF_CAP).isEqualTo(Duration.ofSeconds(30));
    assertThat(WalletResilience.MAX_RETRY_AFTER_MILLIS).isEqualTo(30_000L);

    assertThat(resilience(1, Duration.ofMillis(1), Duration.ofMillis(1), 1).wager()).isNotNull();
    assertThat(resilience(5, Duration.ofSeconds(30), Duration.ofSeconds(30), 64).lookup())
        .isNotNull();

    for (int attempts : new int[] {-1, 0, 6}) {
      assertThatThrownBy(() -> resilience(attempts, Duration.ofMillis(1), Duration.ofMillis(2), 1))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("max-attempts")
          .hasMessageContaining("between 1 and 5");
    }
    for (int concurrency : new int[] {-1, 0, 65}) {
      assertThatThrownBy(
              () -> resilience(1, Duration.ofMillis(1), Duration.ofMillis(2), concurrency))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("max-concurrent-calls")
          .hasMessageContaining("between 1 and 64");
    }
    assertThatThrownBy(() -> resilience(4, Duration.ZERO, Duration.ofMillis(2), 1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("backoff");
    assertThatThrownBy(() -> resilience(4, Duration.ofMillis(-1), Duration.ofMillis(2), 1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("backoff");
    assertThatThrownBy(() -> resilience(4, Duration.ofMillis(1), Duration.ZERO, 1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("backoff");
    assertThatThrownBy(() -> resilience(4, Duration.ofMillis(1), Duration.ofMillis(-1), 1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("backoff");
    assertThatThrownBy(() -> resilience(4, Duration.ofMillis(300), Duration.ofMillis(200), 1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("backoff");
    assertThatThrownBy(() -> resilience(4, Duration.ofMillis(1), Duration.ofMillis(30_001), 1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("max backoff")
        .hasMessageContaining("PT30S");
    assertThatThrownBy(() -> resilience(4, Duration.ofNanos(999_999), Duration.ofMillis(2), 1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(">= 1ms");
    assertThatThrownBy(() -> resilience(4, Duration.ofNanos(1), Duration.ofNanos(999_999), 1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(">= 1ms");
  }

  @Test
  @DisplayName("Retries default to 4 total attempts and only transient attempts are retried")
  void retriesOnlyTransientAttempts() {
    for (int maxAttempts : new int[] {1, 2, 4, 5}) {
      WalletResilience resilience = fastResilience(maxAttempts, 4);
      AtomicInteger calls = new AtomicInteger();
      Supplier<String> failing =
          () -> {
            calls.incrementAndGet();
            throw new WalletResilience.TransientAttemptException("attempt", 0);
          };
      assertThatThrownBy(() -> Retry.decorateSupplier(resilience.wager().retry(), failing).get())
          .isInstanceOf(WalletResilience.TransientAttemptException.class);
      assertThat(calls.get()).isEqualTo(maxAttempts);
    }

    WalletResilience resilience = fastResilience(4, 4);
    for (RuntimeException nonTransient :
        new RuntimeException[] {
          new IllegalStateException("business 4xx"),
          new IllegalArgumentException("non-transient"),
          WalletResilience.GuardDeniedException.wagerAttemptDenied(),
          BulkheadFullException.createBulkheadFullException(resilience.wager().bulkhead()),
          CallNotPermittedException.createCallNotPermittedException(
              resilience.wager().circuitBreaker())
        }) {
      AtomicInteger calls = new AtomicInteger();
      Supplier<String> failing =
          () -> {
            calls.incrementAndGet();
            throw nonTransient;
          };
      assertThatThrownBy(() -> Retry.decorateSupplier(resilience.wager().retry(), failing).get())
          .isSameAs(nonTransient);
      assertThat(calls.get()).as("attempts for %s", nonTransient).isEqualTo(1);
    }

    AtomicInteger successCalls = new AtomicInteger();
    String result =
        Retry.decorateSupplier(
                resilience.lookup().retry(),
                () -> {
                  successCalls.incrementAndGet();
                  return "ok";
                })
            .get();
    assertThat(result).isEqualTo("ok");
    assertThat(successCalls.get()).isEqualTo(1);
  }

  @Test
  @DisplayName("Retry-After is clamped to max backoff/30s and randomized backoff stays bounded")
  void clampsRetryAfterAndBoundsBackoff() {
    WalletResilience resilience = resilience(4, Duration.ofMillis(200), Duration.ofSeconds(2), 4);
    WalletResilience.Instance instance = resilience.wager();

    assertThat(
            retryDelay(
                instance, 1, new WalletResilience.TransientAttemptException("attempt", 120_000L)))
        .isEqualTo(2_000L);
    assertThat(
            retryDelay(
                instance, 1, new WalletResilience.TransientAttemptException("attempt", 150L)))
        .isEqualTo(150L);
    assertThat(
            retryDelay(
                instance, 1, new WalletResilience.TransientAttemptException("attempt", 2_000L)))
        .isEqualTo(2_000L);
    assertThat(
            retryDelay(instance, 1, new WalletResilience.TransientAttemptException("attempt", 1L)))
        .isEqualTo(1L);

    Set<Long> attemptOneSamples = new HashSet<>();
    for (int i = 0; i < 50; i++) {
      long zeroRetryAfter =
          retryDelay(instance, 1, new WalletResilience.TransientAttemptException("attempt", 0L));
      long negativeRetryAfter =
          retryDelay(instance, 1, new WalletResilience.TransientAttemptException("attempt", -5L));
      assertThat(zeroRetryAfter).isBetween(99L, 301L);
      assertThat(negativeRetryAfter).isBetween(99L, 301L);
      attemptOneSamples.add(zeroRetryAfter);
      assertThat(
              retryDelay(
                  instance, 2, new WalletResilience.TransientAttemptException("attempt", 0L)))
          .isBetween(199L, 601L);
      assertThat(
              retryDelay(
                  instance, 4, new WalletResilience.TransientAttemptException("attempt", 0L)))
          .isBetween(799L, 2_000L);
    }
    assertThat(attemptOneSamples).hasSizeGreaterThan(1);

    IntervalBiFunction<Object> interval = instance.retry().getRetryConfig().getIntervalBiFunction();
    assertThat(interval.apply(1, Either.right("non-error-result"))).isBetween(99L, 301L);

    WalletResilience maxCap = resilience(4, Duration.ofSeconds(2), Duration.ofSeconds(30), 4);
    assertThat(
            retryDelay(
                maxCap.wager(),
                1,
                new WalletResilience.TransientAttemptException("attempt", 120_000L)))
        .isEqualTo(30_000L);
    assertThat(
            retryDelay(
                maxCap.wager(),
                1,
                new WalletResilience.TransientAttemptException("attempt", 29_999L)))
        .isEqualTo(29_999L);
    assertThat(
            retryDelay(
                maxCap.wager(),
                1,
                new WalletResilience.TransientAttemptException("attempt", 30_000L)))
        .isEqualTo(30_000L);
  }

  @Test
  @DisplayName("Breaker ignores business/non-transient/control exceptions and isolates instances")
  void breakerIgnoresAndIsolatesInstances() {
    WalletResilience resilience = fastResilience(1, 4);
    CircuitBreaker wagerBreaker = resilience.wager().circuitBreaker();

    for (int i = 0; i < 25; i++) {
      RuntimeException ignored =
          switch (i % 4) {
            case 0 -> new IllegalArgumentException("business 4xx");
            case 1 -> new IllegalStateException("non-transient");
            case 2 -> WalletResilience.GuardDeniedException.wagerAttemptDenied();
            default ->
                CallNotPermittedException.createCallNotPermittedException(
                    resilience.wager().circuitBreaker());
          };
      assertThatThrownBy(() ->
              wagerBreaker.executeSupplier(() -> {
                throw ignored;
              }))
          .isSameAs(ignored);
    }
    assertThat(wagerBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    assertThat(wagerBreaker.getMetrics().getNumberOfFailedCalls()).isZero();

    WalletResilience opening = fastResilience(1, 4);
    CircuitBreaker openingBreaker = opening.wager().circuitBreaker();
    for (int i = 0; i < 19; i++) {
      assertThatThrownBy(() ->
              openingBreaker.executeSupplier(() -> {
                throw new WalletResilience.TransientAttemptException("attempt", 0);
              }))
          .isInstanceOf(WalletResilience.TransientAttemptException.class);
    }
    assertThat(openingBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    assertThatThrownBy(() ->
            openingBreaker.executeSupplier(() -> {
              throw new WalletResilience.TransientAttemptException("attempt", 0);
            }))
        .isInstanceOf(WalletResilience.TransientAttemptException.class);
    assertThat(openingBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    assertThatThrownBy(() -> openingBreaker.executeSupplier(() -> "never"))
        .isInstanceOf(CallNotPermittedException.class);

    assertThat(opening.payout().circuitBreaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    assertThat(opening.lookup().circuitBreaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    assertThat(opening.payout().circuitBreaker().executeSupplier(() -> "settled"))
        .isEqualTo("settled");
    assertThat(opening.lookup().circuitBreaker().executeSupplier(() -> "found")).isEqualTo("found");
    assertThat(opening.payout().circuitBreaker().getMetrics().getNumberOfFailedCalls()).isZero();
    assertThat(opening.lookup().circuitBreaker().getMetrics().getNumberOfFailedCalls()).isZero();
  }

  @Test
  @DisplayName("Breaker opens after 20 calls, stays open during 30s, then permits half-open calls")
  void breakerOpenWaitAndHalfOpenPermits() {
    MutableClock clock = new MutableClock(NOW);
    WalletResilience resilience =
        new WalletResilience(1, Duration.ofMillis(1), Duration.ofMillis(2), 4, clock);
    CircuitBreaker breaker = resilience.wager().circuitBreaker();

    for (int i = 0; i < 20; i++) {
      assertThatThrownBy(() ->
              breaker.executeSupplier(() -> {
                throw new WalletResilience.TransientAttemptException("attempt", 0);
              }))
          .isInstanceOf(WalletResilience.TransientAttemptException.class);
    }
    assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

    clock.advance(Duration.ofSeconds(29));
    assertThatThrownBy(() -> breaker.executeSupplier(() -> "too-early"))
        .isInstanceOf(CallNotPermittedException.class);
    assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

    clock.advance(Duration.ofSeconds(1).plusMillis(1));
    for (int i = 0; i < 3; i++) {
      assertThat(breaker.executeSupplier(() -> "ok")).isEqualTo("ok");
    }
    assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
  }

  @Test
  @DisplayName("Bulkhead caps concurrent calls with zero wait and immediate rejection")
  void bulkheadCapsConcurrency() {
    WalletResilience resilience = fastResilience(4, 1);
    io.github.resilience4j.bulkhead.Bulkhead bulkhead = resilience.wager().bulkhead();

    assertThat(bulkhead.tryAcquirePermission()).isTrue();
    assertThat(bulkhead.tryAcquirePermission()).isFalse();
    bulkhead.releasePermission();
    assertThat(bulkhead.tryAcquirePermission()).isTrue();
    bulkhead.releasePermission();
    assertThat(bulkhead.getBulkheadConfig().getMaxWaitDuration()).isEqualTo(Duration.ZERO);
  }

  @Test
  @DisplayName("Attempt exceptions expose safe data and guard denial is not a static throwable")
  void attemptExceptionsAreSafeAndFresh() {
    WalletResilience.TransientAttemptException withNull =
        new WalletResilience.TransientAttemptException(null, 1_500L);
    assertThat(withNull.attemptResult()).isNull();
    assertThat(withNull.retryAfterMillis()).isEqualTo(1_500L);
    assertThat(withNull.getMessage()).isEqualTo("transient wallet attempt");
    assertThat(withNull.getStackTrace()).isEmpty();

    WalletResilience.GuardDeniedException first =
        WalletResilience.GuardDeniedException.wagerAttemptDenied();
    WalletResilience.GuardDeniedException second =
        WalletResilience.GuardDeniedException.wagerAttemptDenied();
    assertThat(first).isNotSameAs(second);
    assertThat(first.getMessage()).isEqualTo("wager attempt guard denied");
    assertThat(first.getStackTrace()).isEmpty();
  }

  private static final class MutableClock extends Clock {
    private Instant instant;

    MutableClock(Instant initial) {
      this.instant = initial;
    }

    void advance(Duration duration) {
      instant = instant.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return instant;
    }
  }
}
