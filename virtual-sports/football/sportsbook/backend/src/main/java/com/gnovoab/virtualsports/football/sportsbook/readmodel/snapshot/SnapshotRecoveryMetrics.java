package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** Bounded-tag snapshot bootstrap/gap recovery metrics (no seriesId/playerId tags). */
@Component
public class SnapshotRecoveryMetrics {

  private final MeterRegistry registry;

  public SnapshotRecoveryMetrics(MeterRegistry registry) {
    this.registry = registry;
  }

  public void recordFailure(String outcome) {
    Counter.builder("vs.feed.snapshot.failures")
        .tag("outcome", outcome)
        .register(registry)
        .increment();
  }

  public void recordApplied() {
    Counter.builder("vs.feed.snapshot.applied").register(registry).increment();
  }
}
