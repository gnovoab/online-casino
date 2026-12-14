package com.gnovoab.casino.player.compliance;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class SimulatedGamstopAdapter implements GamstopPort {

  private static final Logger LOG = LoggerFactory.getLogger(SimulatedGamstopAdapter.class);

  /** Operation-level span / observation name. Carries no PII (NFR observability, ADR section 7). */
  static final String OBSERVATION_NAME = "casino.gamstop.check";

  /** Low-cardinality, non-PII attribute holding the {@link GamstopOutcome} name. */
  static final String OUTCOME_KEY = "gamstop.outcome";

  private final ObservationRegistry observationRegistry;

  public SimulatedGamstopAdapter(ObservationRegistry observationRegistry) {
    this.observationRegistry = observationRegistry;
  }

  /**
   * Simulated Phase 1 GAMSTOP adapter protected by Resilience4j CircuitBreaker and Retry.
   * Fail-closed fallback returns UNAVAILABLE on any unhandled error or open circuit.
   *
   * <p>Aspect order (Resilience4j default): {@code Retry( CircuitBreaker( call ) )}. Retry is the
   * outermost decorator, so each attempt is recorded by the circuit breaker and re-tried on
   * transient failure. The single fallback therefore lives on {@code @Retry} only: a {@code
   * fallbackMethod} on the inner {@code @CircuitBreaker} would swallow the exception before Retry
   * could see it, and retries would never run.
   */
  @Override
  @CircuitBreaker(name = "gamstop")
  @Retry(name = "gamstop", fallbackMethod = "fallbackUnavailable")
  public GamstopOutcome check(GamstopCheckRequest request) {
    // Runs inside the Resilience4j proxies, so every attempt gets its own span; observe() records
    // any thrown exception on the span before rethrowing so retry/fallback behaviour is unchanged.
    Observation observation = Observation.createNotStarted(OBSERVATION_NAME, observationRegistry);
    // Default keeps the tag key set identical on the error path (Prometheus needs consistent keys).
    observation.lowCardinalityKeyValue(OUTCOME_KEY, "ERROR");
    return observation.observe(() -> {
      GamstopOutcome outcome = evaluate(request);
      observation.lowCardinalityKeyValue(OUTCOME_KEY, outcome.name());
      return outcome;
    });
  }

  private static GamstopOutcome evaluate(GamstopCheckRequest request) {
    String email = request.email().toLowerCase(Locale.ROOT);
    if (email.startsWith("gamstop-excluded")) {
      return GamstopOutcome.EXCLUDED;
    }
    if (email.startsWith("gamstop-previous")) {
      return GamstopOutcome.PREVIOUSLY_EXCLUDED;
    }
    if (email.startsWith("gamstop-unavailable")) {
      return GamstopOutcome.UNAVAILABLE;
    }
    return GamstopOutcome.NOT_EXCLUDED;
  }

  @SuppressWarnings("unused")
  private GamstopOutcome fallbackUnavailable(GamstopCheckRequest request, Throwable cause) {
    LOG.warn("GAMSTOP compliance check failed closed: {}", cause.getClass().getSimpleName());
    return GamstopOutcome.UNAVAILABLE;
  }
}
