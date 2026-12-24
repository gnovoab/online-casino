package com.gnovoab.virtualsports.football.sportsbook.readmodel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class MatchReadModelQueryServiceTest {

  private final MatchReadModelService readModel = mock(MatchReadModelService.class);
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:05:30Z"));
  private final MatchReadModelQueryService service =
      new MatchReadModelQueryService(readModel, new MarketStateEvaluator(), clock);

  private MatchRow match(String seriesId, boolean quarantined) {
    return new MatchRow(
        seriesId,
        "virtual-league-s1",
        "Virtual Soccer League",
        "Home FC",
        "Away FC",
        Instant.parse("2026-12-17T13:30:00Z"),
        2,
        quarantined,
        quarantined ? "INVALID_EVENT_SCHEMA" : null,
        quarantined ? clock.instant() : null,
        ReplayState.NONE,
        null,
        null,
        null,
        null,
        clock.instant(),
        clock.instant());
  }

  private MarketSelectionRow selection(
      String seriesId,
      String marketId,
      String name,
      String code,
      SelectionStatus status,
      String odds,
      Instant validUntil) {
    return new MarketSelectionRow(
        UUID.randomUUID(),
        seriesId,
        marketId,
        name,
        code,
        status,
        new BigDecimal(odds),
        1,
        validUntil,
        2,
        clock.instant(),
        clock.instant());
  }

  @Test
  void returnsEmptyPageWhenNoMatches() {
    when(readModel.countMatches()).thenReturn(0L);
    var list = service.listMatches(0, 20);
    assertThat(list.items()).isEmpty();
    assertThat(list.totalItems()).isZero();
    assertThat(list.totalPages()).isZero();
    assertThat(list.generatedAt()).isEqualTo(clock.instant());
    assertThat(list.page()).isZero();
    assertThat(list.pageSize()).isEqualTo(20);
  }

  @Test
  void mapsMarketsSelectionsWithEffectiveAvailabilityAndDeterministicOrder() {
    Instant fresh = clock.instant().plusSeconds(30);
    Instant expired = clock.instant().minusSeconds(1);
    MatchRow match = match("vf-1", false);
    when(readModel.countMatches()).thenReturn(1L);
    when(readModel.findMatchesPage(20, 0L)).thenReturn(List.of(match));
    MarketSelectionRow openHome =
        selection("vf-1", "1X2", "Match Result", "HOME", SelectionStatus.OPEN, "2.1000", fresh);
    MarketSelectionRow openDraw =
        selection("vf-1", "1X2", "Match Result", "DRAW", SelectionStatus.OPEN, "3.40", fresh);
    MarketSelectionRow suspendedAway =
        selection("vf-1", "1X2", "Match Result", "AWAY", SelectionStatus.SUSPENDED, "2.5", fresh);
    MarketSelectionRow expiredOver =
        selection("vf-1", "BTTS", "", "YES", SelectionStatus.OPEN, "10.0000", expired);
    MarketSelectionRow closedNo =
        selection("vf-1", "BTTS", "", "NO", SelectionStatus.OPEN, "2.5", fresh);
    MarketSelectionRow openBtts =
        selection("vf-1", "BTTS", "", "MAYBE", SelectionStatus.OPEN, "2.5", fresh);
    when(readModel.listSelectionsBySeries("vf-1"))
        .thenReturn(List.of(openDraw, openHome, suspendedAway, expiredOver, closedNo, openBtts));
    when(readModel.resultSelectionIds("vf-1")).thenReturn(Set.of(closedNo.id()));

    var list = service.listMatches(0, 20);
    assertThat(list.totalPages()).isEqualTo(1);
    assertThat(list.items()).hasSize(1);
    var view = list.items().get(0);
    assertThat(view.seriesId()).isEqualTo("vf-1");
    assertThat(view.competitionName()).isEqualTo("Virtual Soccer League");
    assertThat(view.markets()).hasSize(2);
    // sorted by marketId
    assertThat(view.markets().get(0).marketId()).isEqualTo("1X2");
    assertThat(view.markets().get(0).name()).isEqualTo("Match Result");
    assertThat(view.markets().get(0).status()).isEqualTo("SUSPENDED");
    assertThat(view.markets().get(0).selections())
        .extracting(MatchReadModelQueryService.SelectionView::selectionCode)
        .containsExactly("AWAY", "DRAW", "HOME");
    assertThat(view.markets().get(0).selections().get(2).status()).isEqualTo("OPEN");
    assertThat(view.markets().get(0).selections().get(2).odds()).isEqualTo("2.10");
    assertThat(view.markets().get(0).selections().get(0).status()).isEqualTo("SUSPENDED");
    var btts = view.markets().get(1);
    // blank market name falls back to marketId
    assertThat(btts.name()).isEqualTo("BTTS");
    assertThat(btts.status()).isEqualTo("CLOSED");
    assertThat(btts.selections())
        .extracting(MatchReadModelQueryService.SelectionView::status)
        .containsExactly("OPEN", "CLOSED", "EXPIRED");
    assertThat(view.markets().get(1).selections().get(0).selectionCode()).isEqualTo("MAYBE");
    assertThat(btts.selections().get(2).odds()).isEqualTo("10");
  }

  @Test
  void afterKickoffOpenSelectionWithUnexpiredOddsIsExpired() {
    clock.set(Instant.parse("2026-12-17T13:30:01Z"));
    MatchRow match = match("vf-k", false);
    when(readModel.countMatches()).thenReturn(1L);
    when(readModel.findMatchesPage(20, 0L)).thenReturn(List.of(match));
    when(readModel.listSelectionsBySeries("vf-k"))
        .thenReturn(
            List.of(
                selection(
                    "vf-k",
                    "1X2",
                    "Res",
                    "HOME",
                    SelectionStatus.OPEN,
                    "2.0",
                    clock.instant().plusSeconds(60))));
    when(readModel.resultSelectionIds("vf-k")).thenReturn(Set.of());
    var view = service.listMatches(0, 20).items().get(0);
    assertThat(view.markets().get(0).status()).isEqualTo("EXPIRED");
    assertThat(view.markets().get(0).selections().get(0).status()).isEqualTo("EXPIRED");
  }

  @Test
  void quarantinedMatchMakesEverySelectionSuspended() {
    MatchRow match = match("vf-q", true);
    when(readModel.countMatches()).thenReturn(1L);
    when(readModel.findMatchesPage(20, 0L)).thenReturn(List.of(match));
    when(readModel.listSelectionsBySeries("vf-q"))
        .thenReturn(
            List.of(
                selection(
                    "vf-q",
                    "1X2",
                    "Res",
                    "HOME",
                    SelectionStatus.OPEN,
                    "2.0",
                    clock.instant().plusSeconds(10))));
    when(readModel.resultSelectionIds("vf-q")).thenReturn(Set.of());
    var view = service.listMatches(0, 20).items().get(0);
    assertThat(view.markets().get(0).status()).isEqualTo("SUSPENDED");
    assertThat(view.markets().get(0).selections().get(0).status()).isEqualTo("SUSPENDED");
  }

  @Test
  void offsetBeyondTotalSkipsPageQueryAndPageBounds() {
    when(readModel.countMatches()).thenReturn(3L);
    var list = service.listMatches(1, 3);
    assertThat(list.items()).isEmpty();
    assertThat(list.totalPages()).isEqualTo(1);
    verify(readModel, org.mockito.Mockito.never()).findMatchesPage(3, 3L);
    when(readModel.findMatchesPage(3, 0L)).thenReturn(List.of());
    assertThat(service.listMatches(0, 3).items()).isEmpty();
  }

  @Test
  void findMatchRowAndGetMatch() {
    MatchRow match = match("vf-1", false);
    when(readModel.findMatch("vf-1")).thenReturn(Optional.of(match));
    assertThat(service.findMatchRow("vf-1")).contains(match);
    assertThat(service.getMatch("vf-1")).isEqualTo(match);
    when(readModel.findMatch("missing")).thenReturn(Optional.empty());
    assertThat(service.findMatchRow("missing")).isEmpty();
    assertThatThrownBy(() -> service.getMatch("missing"))
        .isInstanceOf(SportsbookApiException.class)
        .extracting(ex -> ((SportsbookApiException) ex).errorCode())
        .isEqualTo(SportsbookErrorCode.MATCH_NOT_FOUND);
  }

  @Test
  void formatOddsNormalizesScaleAndExponent() {
    assertThat(MatchReadModelQueryService.formatOdds(new BigDecimal("2.1000"))).isEqualTo("2.10");
    assertThat(MatchReadModelQueryService.formatOdds(new BigDecimal("2.1"))).isEqualTo("2.10");
    assertThat(MatchReadModelQueryService.formatOdds(new BigDecimal("3"))).isEqualTo("3");
    assertThat(MatchReadModelQueryService.formatOdds(new BigDecimal("1E+2"))).isEqualTo("100");
    assertThat(MatchReadModelQueryService.formatOdds(new BigDecimal("1.2340"))).isEqualTo("1.234");
  }
}
