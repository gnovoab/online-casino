package com.gnovoab.casino.player.compliance;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class SimulatedGamstopAdapter implements GamstopPort {

  private static final Logger LOG = LoggerFactory.getLogger(SimulatedGamstopAdapter.class);

  /**
   * Simulated Phase 1 GAMSTOP adapter protected by Resilience4j CircuitBreaker and Retry.
   * Fail-closed fallback returns UNAVAILABLE on any unhandled error or open circuit.
   */
  @Override
  @CircuitBreaker(name = "gamstop", fallbackMethod = "fallbackUnavailable")
  @Retry(name = "gamstop", fallbackMethod = "fallbackUnavailable")
  public GamstopOutcome check(GamstopCheckRequest request) {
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
