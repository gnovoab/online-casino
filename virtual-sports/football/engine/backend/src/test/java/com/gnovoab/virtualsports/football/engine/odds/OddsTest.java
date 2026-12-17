package com.gnovoab.virtualsports.football.engine.odds;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.engine.odds.pricing.DeterministicOddsCalculator;
import com.gnovoab.virtualsports.football.engine.outbox.payload.OddsContextInfo;
import com.gnovoab.virtualsports.football.engine.outbox.payload.OddsEventPayload;
import com.gnovoab.virtualsports.football.engine.outbox.payload.OddsMarket;
import com.gnovoab.virtualsports.football.engine.outbox.payload.OddsSelection;
import com.gnovoab.virtualsports.football.engine.simulation.SeededRng;
import com.gnovoab.virtualsports.football.engine.testsupport.NullValues;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Engine deterministic odds pricing and snapshot factory")
class OddsTest {

  private final OddsSnapshotFactory factory = new OddsSnapshotFactory();

  @Test
  @DisplayName("DeterministicOddsCalculator replays identical odds for the same seed")
  void deterministicCalculatorReplaysSameSeed() {
    DeterministicOddsCalculator calculator = new DeterministicOddsCalculator(SeededRng::new);
    OddsQuote first = calculator.quote(42L);
    OddsQuote second = calculator.quote(42L);

    assertThat(first).isEqualTo(second);
    assertThat(first)
        .isEqualTo(
            new OddsQuote(new BigDecimal("2.13"), new BigDecimal("5.97"), new BigDecimal("2.22")));
    assertThat(calculator.quote(0L))
        .isEqualTo(
            new OddsQuote(new BigDecimal("1.86"), new BigDecimal("3.84"), new BigDecimal("3.45")));
    assertThat(first.home()).isEqualByComparingTo(second.home());
    assertThat(first.draw().scale()).isEqualTo(2);
    assertThat(first.away().scale()).isEqualTo(2);
    assertThat(List.of(first.home(), first.draw(), first.away()))
        .allSatisfy(odds -> assertThat(odds).isPositive());
  }

  @Test
  @DisplayName("OddsFormat formats canonical positive decimal strings scale 2..4")
  void formatsCanonicalDecimalStrings() {
    assertThat(OddsFormat.format(new BigDecimal("2.1000"))).isEqualTo("2.10");
    assertThat(OddsFormat.format(new BigDecimal("2.1234"))).isEqualTo("2.1234");
    assertThat(OddsFormat.format(new BigDecimal("10"))).isEqualTo("10.00");
    assertThat(OddsFormat.format(new BigDecimal("1.5"))).isEqualTo("1.50");
  }

  @Test
  @DisplayName("OddsFormat rejects zero, negative, excessive scale, and non-positive values")
  void rejectsInvalidOdds() {
    assertThatThrownBy(() -> OddsFormat.format(BigDecimal.ZERO))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("odds must be positive");
    assertThatThrownBy(() -> OddsFormat.format(new BigDecimal("-1.20")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("odds must be positive");
    assertThatThrownBy(() -> OddsFormat.format(new BigDecimal("2.12345")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(OddsFormat.sameOdds(new BigDecimal("2.1"), new BigDecimal("2.1000"))).isTrue();
  }

  @Test
  @DisplayName("OddsQuote resolves each selection code and rejects invalid values")
  void oddsQuoteResolvesAndValidates() {
    OddsQuote quote =
        new OddsQuote(new BigDecimal("2.10"), new BigDecimal("3.40"), new BigDecimal("3.25"));

    assertThat(quote.oddsFor("HOME")).isEqualTo(new BigDecimal("2.10"));
    assertThat(quote.oddsFor("DRAW")).isEqualTo(new BigDecimal("3.40"));
    assertThat(quote.oddsFor("AWAY")).isEqualTo(new BigDecimal("3.25"));
    assertThatThrownBy(() -> quote.oddsFor("OTHER")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OddsQuote(BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.ONE))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new OddsQuote(NullValues.nullBigDecimal(), BigDecimal.ONE, BigDecimal.ONE))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("nextVersion keeps version when odds values are unchanged")
  void keepsVersionWhenUnchanged() {
    OddsQuote quote =
        new OddsQuote(new BigDecimal("2.10"), new BigDecimal("3.40"), new BigDecimal("3.25"));
    Map<String, BigDecimal> current =
        Map.of(
            "HOME",
            new BigDecimal("2.1000"),
            "DRAW",
            new BigDecimal("3.40"),
            "AWAY",
            new BigDecimal("3.25"));

    assertThat(factory.nextVersion(1L, current, quote)).isEqualTo(1L);
  }

  @Test
  @DisplayName("nextVersion increments exactly once when any odds value changes or is missing")
  void incrementsVersionWhenChanged() {
    OddsQuote quote =
        new OddsQuote(new BigDecimal("2.10"), new BigDecimal("3.40"), new BigDecimal("3.25"));
    Map<String, BigDecimal> changed =
        Map.of(
            "HOME",
            new BigDecimal("2.11"),
            "DRAW",
            new BigDecimal("3.40"),
            "AWAY",
            new BigDecimal("3.25"));
    Map<String, BigDecimal> missing = Map.of("HOME", new BigDecimal("2.10"));

    assertThat(factory.nextVersion(1L, changed, quote)).isEqualTo(2L);
    assertThat(factory.nextVersion(1L, missing, quote)).isEqualTo(2L);
    assertThatThrownBy(() -> factory.nextVersion(0L, changed, quote))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("builds ODDS payload and market snapshot with string decimal odds")
  void buildsOddsPayloadAndMarketSnapshot() {
    Instant occurredAt = Instant.parse("2026-12-17T12:05:00Z");
    Instant validUntil = Instant.parse("2026-12-17T12:06:00Z");
    OddsContextInfo info = factory.info("virtual-league-s1", "12345");
    List<OddsMarket> markets =
        factory.marketSnapshot(
            "1X2",
            "Match Result (1X2)",
            com.gnovoab.virtualsports.football.engine.match.MarketStatus.OPEN,
            List.of(
                new OddsSnapshotFactory.SelectionOdds(
                    "HOME",
                    com.gnovoab.virtualsports.football.engine.match.MarketStatus.OPEN,
                    new BigDecimal("2.10")),
                new OddsSnapshotFactory.SelectionOdds(
                    "DRAW",
                    com.gnovoab.virtualsports.football.engine.match.MarketStatus.OPEN,
                    new BigDecimal("3.40")),
                new OddsSnapshotFactory.SelectionOdds(
                    "AWAY",
                    com.gnovoab.virtualsports.football.engine.match.MarketStatus.OPEN,
                    new BigDecimal("3.25"))));
    OddsEventPayload payload =
        factory.buildPayload(
            "vf-20261217-001",
            2L,
            "3fa85f64-5717-4562-b3fc-2c963f66afa6",
            occurredAt,
            validUntil,
            1L,
            info,
            markets);

    assertThat(payload.snapshotType().name()).isEqualTo("PRE_MATCH");
    assertThat(payload.info())
        .isEqualTo(new OddsContextInfo("pre-match", "virtual-league-s1", "round-1", "seed-12345"));
    assertThat(payload.markets()).hasSize(1);
    assertThat(payload.markets().get(0).selections())
        .extracting(OddsSelection::odds)
        .containsExactly("2.10", "3.40", "3.25");
  }
}
