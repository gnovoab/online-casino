package com.gnovoab.virtualsports.football.sportsbook.bet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.bet.persistence.BetsRepository;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelQueryService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.ReplayState;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class BetQueryServiceTest {

  private final BetsRepository bets = mock(BetsRepository.class);
  private final MatchReadModelQueryService matches = mock(MatchReadModelQueryService.class);
  private final BetQueryService service = new BetQueryService(bets, matches);
  private final UUID playerId = UUID.randomUUID();
  private final UUID betId = UUID.randomUUID();
  private final Instant now = Instant.parse("2026-12-17T12:00:00Z");

  private BetRow row(BetStatus status, String failureCode, Integer failureHttp) {
    return new BetRow(
        betId,
        playerId,
        "vf-1",
        UUID.randomUUID(),
        "1X2",
        "HOME",
        new BigDecimal("2.50"),
        new BigDecimal("2.1000"),
        1,
        new BigDecimal("2.10"),
        "key",
        "hash",
        status,
        failureCode,
        failureHttp,
        null,
        null,
        new BigDecimal("5.25"),
        now,
        null,
        null,
        null,
        null,
        0,
        null,
        null,
        null,
        now,
        now);
  }

  private MatchRow match() {
    return new MatchRow(
        "vf-1",
        "league",
        "League",
        "Home",
        "Away",
        Instant.parse("2026-12-17T13:30:00Z"),
        1,
        false,
        null,
        null,
        ReplayState.NONE,
        null,
        null,
        null,
        null,
        now,
        now);
  }

  @Test
  void getBetScopesOwnershipAndCollapsesMissingToBetNotFound() {
    when(bets.findByIdAndPlayerId(betId, playerId))
        .thenReturn(Optional.of(row(BetStatus.OPEN, null, null)));
    when(matches.findMatchRow("vf-1")).thenReturn(Optional.of(match()));
    BetView view = service.getBet(playerId, betId);
    assertThat(view.betId()).isEqualTo(betId);
    assertThat(view.currency()).isEqualTo("PLAY");
    assertThat(view.acceptedOdds()).isEqualTo("2.10");
    assertThat(view.payoutAmount()).isNull();
    assertThat(view.failureCode()).isNull();
    assertThat(view.homeTeam()).isEqualTo("Home");
    assertThat(view.awayTeam()).isEqualTo("Away");
    assertThat(view.kickoffAt()).isEqualTo(Instant.parse("2026-12-17T13:30:00Z"));

    when(bets.findByIdAndPlayerId(betId, playerId)).thenReturn(Optional.empty());
    assertThatThrownBy(() -> service.getBet(playerId, betId))
        .isInstanceOf(SportsbookApiException.class)
        .extracting(ex -> ((SportsbookApiException) ex).errorCode())
        .isEqualTo(SportsbookErrorCode.BET_NOT_FOUND);
  }

  @Test
  void toViewExposesPayoutOnlyForWinningStatesAndFailureCodeOnlyForFailed() {
    when(matches.findMatchRow("vf-1")).thenReturn(Optional.of(match()));
    BetView winPending = service.toView(row(BetStatus.SETTLED_WIN_PAYOUT_PENDING, "IGNORED", 500));
    assertThat(winPending.payoutAmount()).isEqualByComparingTo("5.25");
    assertThat(winPending.failureCode()).isNull();
    BetView won = service.toView(row(BetStatus.SETTLED_WON, null, null));
    assertThat(won.payoutAmount()).isEqualByComparingTo("5.25");
    BetView lost = service.toView(row(BetStatus.SETTLED_LOST, null, null));
    assertThat(lost.payoutAmount()).isNull();
    BetView failed = service.toView(row(BetStatus.FAILED, "SELF_EXCLUDED", 403));
    assertThat(failed.failureCode()).isEqualTo("SELF_EXCLUDED");
    assertThat(failed.payoutAmount()).isNull();
    BetView openWithFailure = service.toView(row(BetStatus.OPEN, "X", 400));
    assertThat(openWithFailure.failureCode()).isNull();
  }

  @Test
  void toViewFallsBackWhenMatchMissing() {
    when(matches.findMatchRow("vf-1")).thenReturn(Optional.empty());
    BetView view = service.toView(row(BetStatus.OPEN, null, null));
    assertThat(view.homeTeam()).isEqualTo("UNKNOWN");
    assertThat(view.awayTeam()).isEqualTo("UNKNOWN");
    assertThat(view.kickoffAt()).isEqualTo(now);
  }

  @Test
  void listBetsPaginatesFiltersAndHandlesEmptyAndPastEnd() {
    when(bets.countByPlayer(playerId, null)).thenReturn(0L);
    BetPage empty = service.listBets(playerId, null, 0, 20);
    assertThat(empty.items()).isEmpty();
    assertThat(empty.totalPages()).isZero();

    when(bets.countByPlayer(playerId, BetStatus.OPEN)).thenReturn(45L);
    when(bets.findPageByPlayer(playerId, BetStatus.OPEN, 20, 0L))
        .thenReturn(List.of(row(BetStatus.OPEN, null, null)));
    when(matches.findMatchRow("vf-1")).thenReturn(Optional.of(match()));
    BetPage page = service.listBets(playerId, BetStatus.OPEN, 0, 20);
    assertThat(page.items()).hasSize(1);
    assertThat(page.totalItems()).isEqualTo(45L);
    assertThat(page.totalPages()).isEqualTo(3);

    BetPage beyond = service.listBets(playerId, BetStatus.OPEN, 3, 20);
    assertThat(beyond.items()).isEmpty();
  }
}
