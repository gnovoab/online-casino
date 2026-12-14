package com.gnovoab.casino.player.compliance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.springboot3.circuitbreaker.autoconfigure.CircuitBreakerAutoConfiguration;
import io.github.resilience4j.springboot3.retry.autoconfigure.RetryAutoConfiguration;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * Verifies the real Resilience4j aspect chain around {@link SimulatedGamstopAdapter}: {@code Retry}
 * must run before the fallback, and the circuit breaker must still record failures, open, and fail
 * closed ({@link GamstopOutcome#UNAVAILABLE}, which the registration flow maps to HTTP 503).
 */
@DisplayName("GAMSTOP resilience: retry before fail-closed fallback")
@SpringBootTest(
    classes = GamstopResilienceIntegrationTest.TestConfig.class,
    properties = {
      "resilience4j.retry.instances.gamstop.wait-duration=1ms",
      "resilience4j.retry.instances.gamstop.exponential-backoff-multiplier=1"
    })
class GamstopResilienceIntegrationTest {

  /** Total attempts configured by {@code resilience4j.retry.instances.gamstop.max-attempts}. */
  private static final int MAX_ATTEMPTS = 4;

  private static final int WINDOW = 20;

  @Configuration
  @Import(SimulatedGamstopAdapter.class)
  @ImportAutoConfiguration({
    AopAutoConfiguration.class,
    CircuitBreakerAutoConfiguration.class,
    RetryAutoConfiguration.class
  })
  static class TestConfig {
    @Bean
    AttemptCounter attemptCounter() {
      return new AttemptCounter();
    }

    @Bean
    ObservationRegistry observationRegistry(AttemptCounter counter) {
      ObservationRegistry registry = ObservationRegistry.create();
      registry.observationConfig().observationHandler(counter);
      return registry;
    }
  }

  /** Counts one tick per adapter invocation attempt (each attempt starts its own observation). */
  static final class AttemptCounter implements ObservationHandler<Observation.Context> {
    private final AtomicInteger attempts = new AtomicInteger();

    @Override
    public boolean supportsContext(Observation.Context context) {
      return SimulatedGamstopAdapter.OBSERVATION_NAME.equals(context.getName());
    }

    @Override
    public void onStart(Observation.Context context) {
      attempts.incrementAndGet();
    }

    int get() {
      return attempts.get();
    }

    void reset() {
      attempts.set(0);
    }
  }

  @Autowired private GamstopPort gamstop;
  @Autowired private AttemptCounter counter;
  @Autowired private CircuitBreakerRegistry circuitBreakers;

  @BeforeEach
  void resetState() {
    counter.reset();
    circuitBreakers.circuitBreaker("gamstop").reset();
  }

  @Test
  @DisplayName("Persistent transient failure is retried max-attempts times, then fails closed")
  void retriesAllAttemptsThenFailsClosed() {
    assertThat(gamstop.check(failing())).isEqualTo(GamstopOutcome.UNAVAILABLE);

    assertThat(counter.get()).isEqualTo(MAX_ATTEMPTS);
    assertThat(circuitBreakers.circuitBreaker("gamstop").getMetrics().getNumberOfFailedCalls())
        .isEqualTo(MAX_ATTEMPTS);
  }

  @Test
  @DisplayName("A transient failure followed by success returns the real outcome after a retry")
  void recoversOnRetry() {
    GamstopCheckRequest flaky = mock(GamstopCheckRequest.class);
    when(flaky.email())
        .thenThrow(new IllegalStateException("transient"))
        .thenReturn("gamstop-excluded@example.com");

    assertThat(gamstop.check(flaky)).isEqualTo(GamstopOutcome.EXCLUDED);

    assertThat(counter.get()).isEqualTo(2);
    CircuitBreaker.Metrics metrics = circuitBreakers.circuitBreaker("gamstop").getMetrics();
    assertThat(metrics.getNumberOfFailedCalls()).isEqualTo(1);
    assertThat(metrics.getNumberOfSuccessfulCalls()).isEqualTo(1);
  }

  @Test
  @DisplayName("Circuit opens at the threshold, then rejects without retrying and fails closed")
  void circuitOpensAndFailsClosedWithoutRetry() {
    CircuitBreaker breaker = circuitBreakers.circuitBreaker("gamstop");
    GamstopCheckRequest failing = failing();

    // Every attempt is recorded by the breaker; the 20-call window fills during the fifth request.
    int requests = 0;
    while (breaker.getState() != CircuitBreaker.State.OPEN && requests < WINDOW) {
      assertThat(gamstop.check(failing)).isEqualTo(GamstopOutcome.UNAVAILABLE);
      requests++;
    }

    assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    assertThat(requests).isEqualTo(WINDOW / MAX_ATTEMPTS);

    counter.reset();
    assertThat(gamstop.check(request("player@example.com"))).isEqualTo(GamstopOutcome.UNAVAILABLE);
    assertThat(counter.get()).as("open circuit must not invoke or retry the call").isZero();
    assertThat(breaker.getMetrics().getNumberOfNotPermittedCalls()).isEqualTo(1);
  }

  private static GamstopCheckRequest failing() {
    GamstopCheckRequest broken = mock(GamstopCheckRequest.class);
    when(broken.email()).thenThrow(new IllegalStateException("simulated upstream failure"));
    return broken;
  }

  private static GamstopCheckRequest request(String email) {
    return new GamstopCheckRequest("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA", email);
  }
}
