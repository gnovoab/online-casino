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

  @Test
  @DisplayName("Wallet outcomes use exact bounded operation/outcome allowlists and drop unknowns")
  void recordsBoundedWalletOutcomes() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    SlotMetrics metrics = new SlotMetrics(registry);
    java.util.List<String> operations = java.util.List.of("wager", "payout", "lookup");
    java.util.List<String> outcomes =
        java.util.List.of(
            "success", "replayed", "nonretryable", "transient", "ambiguous", "circuit_open");
    for (String operation : operations) {
      for (String outcome : outcomes) {
        metrics.recordWalletOutcome(operation, outcome);
      }
    }
    metrics.recordWalletOutcome("wager", "lease_lost");
    metrics.recordWalletOutcome("wager", "not_found");
    metrics.recordWalletOutcome("player", "success");
    metrics.recordWalletOutcome("wager", "UNKNOWN");
    metrics.recordWalletOutcome("", "");

    for (String operation : operations) {
      for (String outcome : outcomes) {
        assertThat(
                registry
                    .get(SlotMetrics.WALLET_OUTCOMES_COUNTER)
                    .tag("operation", operation)
                    .tag("outcome", outcome)
                    .counter()
                    .count())
            .isEqualTo(1.0);
      }
    }
    assertThat(
            registry.find(SlotMetrics.WALLET_OUTCOMES_COUNTER).tag("operation", "wager").counters())
        .hasSize(outcomes.size());
    for (Meter meter : registry.getMeters()) {
      assertThat(
              meter.getId().getTags().stream()
                  .map(io.micrometer.core.instrument.Tag::getKey)
                  .toList())
          .as("meter %s tags", meter.getId().getName())
          .containsExactlyInAnyOrder("operation", "outcome");
    }
  }

  @Test
  @DisplayName("Sweeper metrics use exact bounded outcome allowlist and no player/round tags")
  void recordsBoundedSweeperMetrics() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    SlotMetrics metrics = new SlotMetrics(registry);
    metrics.recordSweeperStuck();
    metrics.recordSweeperReconciliationRequired();
    java.util.List<String> outcomes =
        java.util.List.of(
            "settled",
            "payout_pending",
            "wager_unknown",
            "failed",
            "reconciliation_required",
            "lease_lost");
    for (String outcome : outcomes) {
      metrics.recordSweeperOutcome(outcome);
    }
    metrics.recordSweeperOutcome("UNKNOWN");
    metrics.recordSweeperOutcome("player-123");
    metrics.recordSweeperOutcome("");

    assertThat(registry.get(SlotMetrics.SWEEPER_STUCK_COUNTER).counter().count()).isEqualTo(1.0);
    assertThat(registry.get(SlotMetrics.SWEEPER_RECONCILIATION_COUNTER).counter().count())
        .isEqualTo(1.0);
    for (String outcome : outcomes) {
      assertThat(
              registry
                  .get(SlotMetrics.SWEEPER_OUTCOMES_COUNTER)
                  .tag("outcome", outcome)
                  .counter()
                  .count())
          .isEqualTo(1.0);
    }
    assertThat(registry.find(SlotMetrics.SWEEPER_OUTCOMES_COUNTER).counters())
        .hasSize(outcomes.size());
    for (Meter meter : registry.getMeters()) {
      assertThat(
              meter.getId().getTags().stream()
                  .map(io.micrometer.core.instrument.Tag::getKey)
                  .toList())
          .as("meter %s tags", meter.getId().getName())
          .doesNotContain("playerId", "roundId", "game_id", "authorization", "cookie");
    }
  }
}
