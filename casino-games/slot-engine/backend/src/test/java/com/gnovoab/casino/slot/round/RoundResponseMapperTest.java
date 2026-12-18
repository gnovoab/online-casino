package com.gnovoab.casino.slot.round;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("RoundResponseMapper — contract mapping without fabricated money")
class RoundResponseMapperTest {

  private static final Instant T0 = Instant.parse("2026-12-17T12:00:00Z");

  @Test
  @DisplayName("Maps all fields, parseable steps, and scale-2 decimals")
  void mapsPersistedRound() {
    UUID id = UUID.randomUUID();
    UUID playerId = UUID.randomUUID();
    GameRound round =
        new GameRound(
            id,
            playerId,
            "classic-3reel",
            "idem-key-0001",
            "hash",
            RoundStatus.SETTLED,
            20L,
            100L,
            500L,
            "classic-3reel",
            "1.0.0",
            "mathhash",
            "[{\"type\":\"ROUND_COMPLETE\",\"totalWinMinorUnits\":500}]",
            9_900L,
            10_400L,
            null,
            null,
            0,
            null,
            null,
            null,
            null,
            T0,
            T0,
            T0);

    RoundResponse response = RoundResponseMapper.toResponse(round);

    assertThat(response.roundId()).isEqualTo(id);
    assertThat(response.gameId()).isEqualTo("classic-3reel");
    assertThat(response.status()).isEqualTo(RoundStatus.SETTLED);
    assertThat(response.mathModelId()).isEqualTo("classic-3reel");
    assertThat(response.mathVersion()).isEqualTo("1.0.0");
    assertThat(response.mathHash()).isEqualTo("mathhash");
    assertThat(response.totalBet()).isEqualByComparingTo(new BigDecimal("1.00"));
    assertThat(response.totalBet().scale()).isEqualTo(2);
    assertThat(response.totalWin()).isEqualByComparingTo(new BigDecimal("5.00"));
    assertThat(response.balanceAfterWager()).isEqualByComparingTo(new BigDecimal("99.00"));
    assertThat(response.balanceAfterPayout()).isEqualByComparingTo(new BigDecimal("104.00"));
    assertThat(response.currency()).isEqualTo("PLAY");
    java.util.List<java.util.Map<String, Object>> steps =
        java.util.Objects.requireNonNull(response.steps());
    assertThat(steps).hasSize(1);
    assertThat(steps.get(0)).containsEntry("type", "ROUND_COMPLETE");
    assertThat(response.createdAt()).isEqualTo(T0);
    assertThat(response.settledAt()).isEqualTo(T0);
  }

  @Test
  @DisplayName("Unresolved rows keep explicit nulls and never fabricate balances")
  void mapsUnresolvedRoundWithNulls() {
    GameRound round =
        new GameRound(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "classic-3reel",
            "idem-key-0002",
            "hash",
            RoundStatus.WAGER_UNKNOWN,
            20L,
            100L,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            "WAGER_NOT_COMMITTED",
            503,
            1,
            T0,
            null,
            "request-1",
            UUID.randomUUID(),
            T0,
            T0,
            null);

    RoundResponse response = RoundResponseMapper.toResponse(round);

    assertThat(response.status()).isEqualTo(RoundStatus.WAGER_UNKNOWN);
    assertThat(response.totalWin()).isNull();
    assertThat(response.balanceAfterWager()).isNull();
    assertThat(response.balanceAfterPayout()).isNull();
    assertThat(response.steps()).isNull();
    assertThat(response.mathModelId()).isNull();
    assertThat(response.mathVersion()).isNull();
    assertThat(response.mathHash()).isNull();
    assertThat(response.settledAt()).isNull();
    assertThat(response.totalBet()).isEqualByComparingTo(new BigDecimal("1.00"));
  }
}
