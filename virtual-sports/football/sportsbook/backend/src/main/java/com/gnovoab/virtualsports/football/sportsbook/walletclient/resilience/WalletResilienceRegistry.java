package com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience;

import com.gnovoab.virtualsports.football.sportsbook.config.WalletProperties;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.event.CircuitBreakerOnStateTransitionEvent;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Builds and owns four independent Resilience4j policy sets (circuit breaker, retry, bulkhead)
 * named {@code wallet-wager}, {@code wallet-payout}, {@code wallet-refund} and {@code
 * wallet-lookup} so one operation cannot starve another. Metrics/logs carry only bounded operation
 * and transition tags; no players, bets, tokens or request bodies are logged.
 */
public class WalletResilienceRegistry {

  private static final Logger LOG = LoggerFactory.getLogger(WalletResilienceRegistry.class);
  private static final Duration CIRCUIT_OPEN_WAIT = Duration.ofSeconds(30);
  private static final int SLIDING_WINDOW_SIZE = 20;

  private final Map<WalletOperation, WalletOperationPolicies> policies;
  private final MeterRegistry meterRegistry;

  public WalletResilienceRegistry(
      WalletProperties properties, Sleeper sleeper, Clock clock, MeterRegistry meterRegistry) {
    this.meterRegistry = meterRegistry;
    CircuitBreakerConfig circuitBreakerConfig =
        CircuitBreakerConfig.custom()
            .failureRateThreshold(50.0f)
            .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
            .slidingWindowSize(SLIDING_WINDOW_SIZE)
            .minimumNumberOfCalls(SLIDING_WINDOW_SIZE)
            .permittedNumberOfCallsInHalfOpenState(3)
            .waitDurationInOpenState(CIRCUIT_OPEN_WAIT)
            .automaticTransitionFromOpenToHalfOpenEnabled(false)
            .clock(clock)
            .build();
    BulkheadConfig bulkheadConfig =
        BulkheadConfig.custom()
            .maxConcurrentCalls(properties.concurrency().maxConcurrentCalls())
            .maxWaitDuration(Duration.ZERO)
            .build();
    Map<WalletOperation, WalletOperationPolicies> built = new EnumMap<>(WalletOperation.class);
    for (WalletOperation operation : WalletOperation.values()) {
      String name = operation.policyName();
      CircuitBreaker circuitBreaker = CircuitBreaker.of(name, circuitBreakerConfig);
      Retry retry = Retry.of(name, retryConfig(properties, sleeper));
      Bulkhead bulkhead = Bulkhead.of(name, bulkheadConfig);
      registerEvents(operation, circuitBreaker, retry);
      built.put(
          operation, new WalletOperationPolicies(operation, name, circuitBreaker, retry, bulkhead));
    }
    this.policies = Map.copyOf(built);
  }

  private static RetryConfig retryConfig(WalletProperties properties, Sleeper sleeper) {
    return RetryConfig.<RetryableAttempt>custom()
        .maxAttempts(properties.retry().maxAttempts())
        .retryOnResult(RetryableAttempt::retryable)
        .consumeResultBeforeRetryAttempt((attempt, result) -> {
          if (result != null) {
            sleeper.sleep(retryDelay(properties, attempt, result.retryAfterSeconds()));
          }
        })
        // Sleeps are performed through the injected Sleeper in consumeResultBeforeRetryAttempt.
        .intervalBiFunction((attempt, either) -> 0L)
        .build();
  }

  static Duration retryDelay(
      WalletProperties properties, int completedAttempts, @Nullable Integer retryAfterSeconds) {
    Duration base = properties.retry().delayForAttempt(Math.max(0, completedAttempts - 1));
    if (retryAfterSeconds != null && retryAfterSeconds > 0) {
      Duration requested = Duration.ofSeconds(retryAfterSeconds);
      Duration selected = requested.compareTo(base) > 0 ? requested : base;
      return selected.compareTo(properties.retry().maxBackoff()) > 0
          ? properties.retry().maxBackoff()
          : selected;
    }
    long baseMillis = base.toMillis();
    if (baseMillis <= 1) {
      return base;
    }
    long maxJitter = Math.max(1, baseMillis / 4);
    long jitter = Math.floorMod(UUID.randomUUID().getLeastSignificantBits(), maxJitter + 1);
    return Duration.ofMillis(baseMillis - jitter);
  }

  private void registerEvents(
      WalletOperation operation, CircuitBreaker circuitBreaker, Retry retry) {
    circuitBreaker
        .getEventPublisher()
        .onStateTransition(event -> recordStateTransition(operation, event));
    retry
        .getEventPublisher()
        .onRetry(event ->
            Counter.builder("vs.wallet.resilience.retries")
                .tag("operation", operation.policyName())
                .register(meterRegistry)
                .increment());
  }

  private void recordStateTransition(
      WalletOperation operation, CircuitBreakerOnStateTransitionEvent event) {
    String transition = event.getStateTransition().name();
    Counter.builder("vs.wallet.resilience.circuit.transitions")
        .tag("operation", operation.policyName())
        .tag("transition", transition)
        .register(meterRegistry)
        .increment();
    LOG.warn(
        "wallet_circuit_state_transition operation={} transition={}",
        operation.policyName(),
        transition);
  }

  public WalletOperationPolicies policies(WalletOperation operation) {
    return Objects.requireNonNull(policies.get(operation), "unknown wallet operation");
  }

  public void recordCircuitRejected(WalletOperation operation) {
    Counter.builder("vs.wallet.resilience.circuit.rejected")
        .tag("operation", operation.policyName())
        .register(meterRegistry)
        .increment();
  }

  public void recordBulkheadRejected(WalletOperation operation) {
    Counter.builder("vs.wallet.resilience.bulkhead.rejected")
        .tag("operation", operation.policyName())
        .register(meterRegistry)
        .increment();
  }
}
