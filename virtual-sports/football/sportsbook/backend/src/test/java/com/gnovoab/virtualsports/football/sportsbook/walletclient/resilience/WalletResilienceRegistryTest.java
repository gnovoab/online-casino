package com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.sportsbook.config.WalletProperties;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class WalletResilienceRegistryTest {

  private WalletProperties properties() {
    return new WalletProperties(
        URI.create("http://localhost:8080"),
        "virtual-football",
        List.of("virtual-football"),
        new WalletProperties.RateLimits(480, 480, 480, 480),
        new WalletProperties.Timeouts(
            Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(6)),
        new WalletProperties.Retry(4, Duration.ofMillis(200), Duration.ofSeconds(2)),
        Duration.ofSeconds(60),
        Duration.ofMinutes(10),
        new WalletProperties.ServiceJwt(
            "virtual-football",
            "virtual-football",
            "casino-wallet-internal",
            "kid-1",
            "",
            Duration.ofSeconds(60)));
  }

  @Test
  void buildsSeparatePoliciesPerWalletOperation() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    WalletResilienceRegistry resilience =
        new WalletResilienceRegistry(
            properties(),
            Sleeper.noOp(),
            new MutableClock(Instant.parse("2026-12-17T12:00:00Z")),
            registry);
    assertThat(WalletOperation.values())
        .extracting(WalletOperation::policyName)
        .containsExactly("wallet-wager", "wallet-payout", "wallet-refund", "wallet-lookup");
    List<CircuitBreaker> breakers =
        List.of(
            resilience.policies(WalletOperation.WAGER).circuitBreaker(),
            resilience.policies(WalletOperation.PAYOUT).circuitBreaker(),
            resilience.policies(WalletOperation.REFUND).circuitBreaker(),
            resilience.policies(WalletOperation.LOOKUP).circuitBreaker());
    assertThat(breakers).doesNotHaveDuplicates();
    for (WalletOperation operation : WalletOperation.values()) {
      WalletOperationPolicies policies = resilience.policies(operation);
      assertThat(policies.name()).isEqualTo(operation.policyName());
      assertThat(policies.circuitBreaker().getName()).isEqualTo(operation.policyName());
      assertThat(policies.retry().getName()).isEqualTo(operation.policyName());
      assertThat(policies.bulkhead().getName()).isEqualTo(operation.policyName());
      assertThat(policies.retry().getRetryConfig().getMaxAttempts()).isEqualTo(4);
      assertThat(policies.bulkhead().getBulkheadConfig().getMaxConcurrentCalls()).isEqualTo(4);
    }
    CircuitBreaker wagerBreaker = resilience.policies(WalletOperation.WAGER).circuitBreaker();
    assertThat(wagerBreaker.getCircuitBreakerConfig().getFailureRateThreshold()).isEqualTo(50f);
    assertThat(wagerBreaker.getCircuitBreakerConfig().getSlidingWindowSize()).isEqualTo(20);
    assertThat(wagerBreaker.getCircuitBreakerConfig().getMinimumNumberOfCalls()).isEqualTo(20);
    assertThat(wagerBreaker.getCircuitBreakerConfig().getPermittedNumberOfCallsInHalfOpenState())
        .isEqualTo(3);
    resilience.policies(WalletOperation.PAYOUT).circuitBreaker().transitionToOpenState();
    assertThat(
            registry
                .get("vs.wallet.resilience.circuit.transitions")
                .tag("operation", "wallet-payout")
                .tag("transition", "CLOSED_TO_OPEN")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(
            registry.get("vs.wallet.resilience.circuit.transitions").meters().stream()
                .flatMap(meter -> meter.getId().getTags().stream())
                .map(tag -> tag.getKey())
                .distinct()
                .toList())
        .containsExactlyInAnyOrder("operation", "transition");
  }

  @Test
  void retryDelayIsBoundedJitteredExponentialAndHonorsRetryAfter() {
    WalletProperties props = properties();
    for (int i = 0; i < 50; i++) {
      assertThat(WalletResilienceRegistry.retryDelay(props, 1, null))
          .isBetween(Duration.ofMillis(150), Duration.ofMillis(200));
      assertThat(WalletResilienceRegistry.retryDelay(props, 2, null))
          .isBetween(Duration.ofMillis(300), Duration.ofMillis(400));
      assertThat(WalletResilienceRegistry.retryDelay(props, 3, null))
          .isBetween(Duration.ofMillis(600), Duration.ofMillis(800));
      assertThat(WalletResilienceRegistry.retryDelay(props, 8, null))
          .isBetween(Duration.ofMillis(1500), Duration.ofSeconds(2));
    }
    assertThat(WalletResilienceRegistry.retryDelay(props, 1, 1)).isEqualTo(Duration.ofSeconds(1));
    assertThat(WalletResilienceRegistry.retryDelay(props, 3, 1)).isEqualTo(Duration.ofSeconds(1));
    assertThat(WalletResilienceRegistry.retryDelay(props, 1, 0))
        .isBetween(Duration.ofMillis(150), Duration.ofMillis(200));
    assertThat(WalletResilienceRegistry.retryDelay(props, 1, null).isNegative()).isFalse();
    // Huge Retry-After is clamped to configured max-backoff; negative falls back to backoff.
    assertThat(WalletResilienceRegistry.retryDelay(props, 1, 999_999))
        .isEqualTo(Duration.ofSeconds(2));
    assertThat(WalletResilienceRegistry.retryDelay(props, 1, -5))
        .isBetween(Duration.ofMillis(150), Duration.ofMillis(200));
  }
}
