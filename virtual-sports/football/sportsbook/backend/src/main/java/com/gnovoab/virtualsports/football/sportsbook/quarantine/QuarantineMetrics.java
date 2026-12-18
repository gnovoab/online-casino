package com.gnovoab.virtualsports.football.sportsbook.quarantine;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** Bounded-tag quarantine/DLQ metrics (no seriesId/playerId/betId tags). */
@Component
public class QuarantineMetrics {

  private final MeterRegistry registry;
  private final QuarantineBufferRepository buffer;

  public QuarantineMetrics(MeterRegistry registry, QuarantineBufferRepository buffer) {
    this.registry = registry;
    this.buffer = buffer;
    Gauge.builder("vs.quarantine.buffer.rows", buffer, QuarantineBufferRepository::countAllRows)
        .description("Total rows currently held in quarantine_buffer")
        .register(registry);
    Gauge.builder(
            "vs.dlq.publish.pending", buffer, QuarantineBufferRepository::countPendingDlqTriggers)
        .description("Quarantine trigger rows awaiting DLQ alert publication")
        .register(registry);
  }

  public void recordQuarantine(String reason) {
    Counter.builder("vs.quarantine.total").tag("reason", reason).register(registry).increment();
  }

  public void recordDlqPublishFailure(String outcome) {
    Counter.builder("vs.dlq.publish.failures")
        .tag("outcome", outcome)
        .register(registry)
        .increment();
  }
}
