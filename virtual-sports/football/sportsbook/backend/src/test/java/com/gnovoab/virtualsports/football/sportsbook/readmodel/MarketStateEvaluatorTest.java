package com.gnovoab.virtualsports.football.sportsbook.readmodel;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class MarketStateEvaluatorTest {

  private final MarketStateEvaluator evaluator = new MarketStateEvaluator();
  private final Instant validUntil = Instant.parse("2026-12-17T12:06:00Z");

  @Test
  void evaluatesLatticeInFailClosedPrecedenceOrder() {
    Instant before = validUntil.minusSeconds(1);
    Instant at = validUntil;
    Instant after = validUntil.plusSeconds(1);
    // highest rung wins on ties
    assertThat(evaluator.evaluate(true, true, SelectionStatus.CLOSED, validUntil, after))
        .isEqualTo(MarketState.QUARANTINED);
    assertThat(evaluator.evaluate(false, true, SelectionStatus.SUSPENDED, validUntil, after))
        .isEqualTo(MarketState.RESULT_CLOSED);
    assertThat(evaluator.evaluate(false, false, SelectionStatus.SUSPENDED, validUntil, after))
        .isEqualTo(MarketState.ODDS_SUSPENDED);
    assertThat(evaluator.evaluate(false, false, SelectionStatus.CLOSED, validUntil, before))
        .isEqualTo(MarketState.ODDS_SUSPENDED);
    assertThat(evaluator.evaluate(false, false, SelectionStatus.OPEN, validUntil, after))
        .isEqualTo(MarketState.TTL_EXPIRED);
    // inclusive boundary: clock == validUntil is OPEN
    assertThat(evaluator.evaluate(false, false, SelectionStatus.OPEN, validUntil, at))
        .isEqualTo(MarketState.OPEN);
    assertThat(evaluator.evaluate(false, false, SelectionStatus.OPEN, validUntil, before))
        .isEqualTo(MarketState.OPEN);
  }

  @Test
  void mappingsAreHonestAndFailClosed() {
    assertThat(MarketState.QUARANTINED.toAvailability()).isEqualTo(EffectiveAvailability.SUSPENDED);
    assertThat(MarketState.RESULT_CLOSED.toAvailability()).isEqualTo(EffectiveAvailability.CLOSED);
    assertThat(MarketState.ODDS_SUSPENDED.toAvailability())
        .isEqualTo(EffectiveAvailability.SUSPENDED);
    assertThat(MarketState.TTL_EXPIRED.toAvailability()).isEqualTo(EffectiveAvailability.EXPIRED);
    assertThat(MarketState.OPEN.toAvailability()).isEqualTo(EffectiveAvailability.OPEN);
    assertThat(MarketState.OPEN.isBettable()).isTrue();
    assertThat(MarketState.TTL_EXPIRED.isBettable()).isFalse();
    assertThat(MarketState.QUARANTINED.isBettable()).isFalse();
  }

  @Test
  void trivialCompetitionControlIsAlwaysActive() {
    assertThat(new TrivialCompetitionControlAdapter().controlState("anything"))
        .isEqualTo(CompetitionControlState.ACTIVE);
    assertThat(CompetitionControlState.values())
        .containsExactly(
            CompetitionControlState.ACTIVE,
            CompetitionControlState.ODDS_DISABLE,
            CompetitionControlState.ALL_DISABLE);
  }
}
