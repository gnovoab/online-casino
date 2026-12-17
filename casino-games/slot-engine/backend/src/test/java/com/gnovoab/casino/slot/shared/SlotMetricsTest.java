package com.gnovoab.casino.slot.shared;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SlotMetrics — bounded-cardinality metrics without PII tags")
class SlotMetricsTest {

  @Test
  @DisplayName("Records JWKS outcomes, bounded round outcomes, and rate-limit rejections")
  void recordsBoundedMetrics() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    SlotMetrics metrics = new SlotMetrics(registry);

    metrics.recordJwksOutcome("cache_hit");
    metrics.recordJwksOutcome("refresh");
    metrics.recordRoundOutcome("classic-3reel", "SETTLED");
    metrics.recordRoundOutcome("classic-3reel", "VALIDATION_ERROR");
    metrics.recordRoundOutcome("classic-3reel", "NOT_A_STATUS");
    metrics.recordRoundOutcome("   ", "SETTLED");
    metrics.recordRateLimitRejected();

    assertThat(registry.get("slot.jwks.requests").tag("outcome", "cache_hit").counter().count())
        .isEqualTo(1.0);
    assertThat(registry.get("slot.jwks.requests").tag("outcome", "refresh").counter().count())
        .isEqualTo(1.0);
    assertThat(
            registry
                .get("slot.rounds.outcomes")
                .tag("game_id", "classic-3reel")
                .tag("status", "SETTLED")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(
            registry
                .get("slot.rounds.outcomes")
                .tag("game_id", "classic-3reel")
                .tag("status", "UNKNOWN")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(
            registry
                .get("slot.rounds.outcomes")
                .tag("game_id", "invalid")
                .tag("status", "SETTLED")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(registry.get("slot.rate_limit.rejected").counter().count()).isEqualTo(1.0);

    for (Meter meter : registry.getMeters()) {
      assertThat(
              meter.getId().getTags().stream()
                  .map(io.micrometer.core.instrument.Tag::getKey)
                  .toList())
          .as("meter %s tags", meter.getId().getName())
          .doesNotContain("playerId", "roundId", "authorization", "cookie");
    }
  }
}
