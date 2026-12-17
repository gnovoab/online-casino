package com.gnovoab.virtualsports.football.sportsbook.feed;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** Bounded-tag consumer pause/gap/transient-failure metrics (no seriesId/playerId tags). */
@Component
public class FeedMetrics {

  public static final String PAUSE_SEQUENCE_GAP = "sequence_gap";
  public static final String PAUSE_TRANSIENT_DB = "transient_db";
  public static final String PAUSE_UNCLASSIFIED = "unclassified";

  private final MeterRegistry registry;

  public FeedMetrics(MeterRegistry registry) {
    this.registry = registry;
  }

  public void recordSequenceGap() {
    Counter.builder("vs.feed.sequence.gap").register(registry).increment();
  }

  public void recordGapRecovered() {
    Counter.builder("vs.feed.sequence.gap.recovered").register(registry).increment();
  }

  public void recordPartitionPause(String reason) {
    Counter.builder("vs.feed.consumer.pause").tag("reason", reason).register(registry).increment();
  }

  public void recordPartitionResume(String reason) {
    Counter.builder("vs.feed.consumer.resume").tag("reason", reason).register(registry).increment();
  }

  public void recordTransientDbFailure(String exceptionClass) {
    Counter.builder("vs.feed.transient.db.failures")
        .tag("class", exceptionClass)
        .register(registry)
        .increment();
  }
}
