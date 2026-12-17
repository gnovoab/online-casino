package com.gnovoab.virtualsports.football.sportsbook.quarantine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class QuarantineMetricsTest {

  @Test
  void registersBoundedTagMetricsAndGauges() {
    QuarantineBufferRepository repository = mock(QuarantineBufferRepository.class);
    when(repository.countAllRows()).thenReturn(7L);
    when(repository.countPendingDlqTriggers()).thenReturn(3L);
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    QuarantineMetrics metrics = new QuarantineMetrics(registry, repository);
    metrics.recordQuarantine("INVALID_JSON");
    metrics.recordQuarantine("INVALID_JSON");
    metrics.recordDlqPublishFailure("BROKER_ERROR");
    assertThat(registry.get("vs.quarantine.total").tag("reason", "INVALID_JSON").counter().count())
        .isEqualTo(2.0);
    assertThat(
            registry
                .get("vs.dlq.publish.failures")
                .tag("outcome", "BROKER_ERROR")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(registry.get("vs.quarantine.buffer.rows").gauge().value()).isEqualTo(7.0);
    assertThat(registry.get("vs.dlq.publish.pending").gauge().value()).isEqualTo(3.0);
  }
}
