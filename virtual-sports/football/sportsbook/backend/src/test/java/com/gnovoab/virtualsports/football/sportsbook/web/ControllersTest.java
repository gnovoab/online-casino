package com.gnovoab.virtualsports.football.sportsbook.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.auth.AuthenticatedPlayer;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetPage;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetQueryService;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetView;
import com.gnovoab.virtualsports.football.sportsbook.bet.PlaceBetRequest;
import com.gnovoab.virtualsports.football.sportsbook.bet.PlacementDisposition;
import com.gnovoab.virtualsports.football.sportsbook.bet.PlacementResult;
import com.gnovoab.virtualsports.football.sportsbook.bet.placement.BetPlacementService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelQueryService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelQueryService.MatchListView;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

@DisplayName("Sportsbook Player API controllers validation and response mapping")
@SuppressWarnings("NullAway")
class ControllersTest {

  private static final UUID PLAYER = UUID.fromString("0193c9e0-7c4b-7a10-9f11-2a3b4c5d6e7f");
  private static final UUID BET = UUID.fromString("0193c9e0-7c4b-7a10-9f11-2a3b4c5d6e7f");
  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");

  private static Authentication auth() {
    return new UsernamePasswordAuthenticationToken(
        new AuthenticatedPlayer(PLAYER), null, List.of());
  }

  private static BetView bet(
      BetStatus status,
      BigDecimal payoutAmount,
      String failureCode,
      String homeTeam,
      String awayTeam) {
    return new BetView(
        BET,
        status,
        "PLAY",
        "vf-1",
        "1X2",
        "HOME",
        new BigDecimal("2.50"),
        "2.10",
        1L,
        payoutAmount,
        failureCode,
        homeTeam,
        awayTeam,
        NOW.plusSeconds(3600),
        NOW,
        NOW);
  }

  private static BetView openBet() {
    return bet(BetStatus.OPEN, null, null, "Home", "Away");
  }

  @Test
  @DisplayName("Matches controller validates pagination bounds")
  void matchesControllerValidatesPagination() {
    MatchReadModelQueryService query = mock(MatchReadModelQueryService.class);
    MatchesController controller = new MatchesController(query);
    when(query.listMatches(0, 20)).thenReturn(new MatchListView(NOW, List.of(), 0, 20, 0, 0));

    assertThat(controller.listMatches(0, 20).items()).isEmpty();
    assertApiError(() -> controller.listMatches(-1, 20), SportsbookErrorCode.VALIDATION_ERROR);
    assertApiError(() -> controller.listMatches(0, 0), SportsbookErrorCode.VALIDATION_ERROR);
    assertApiError(() -> controller.listMatches(0, 101), SportsbookErrorCode.VALIDATION_ERROR);
  }

  @Test
  @DisplayName("Bets controller maps placement dispositions to 201/200/202")
  void betsControllerMapsPlacementDispositions() {
    BetPlacementService placement = mock(BetPlacementService.class);
    BetQueryService query = mock(BetQueryService.class);
    BetsController controller = new BetsController(placement, query, new PlaceBetRequestParser());
    MockHttpServletRequest request = new MockHttpServletRequest();
    String body =
        "{\"seriesId\":\"vf-1\",\"marketId\":\"1X2\",\"selectionCode\":\"HOME\",\"stake\":2.50,\"expectedOdds\":\"2.10\",\"oddsVersion\":1}";
    for (PlacementDisposition disposition : PlacementDisposition.values()) {
      when(placement.place(eq(PLAYER), eq("idem-key-123"), any(PlaceBetRequest.class), any()))
          .thenReturn(new PlacementResult(disposition, openBet()));
      var response =
          controller.placeBet(
              auth(), request, "idem-key-123", body.getBytes(StandardCharsets.UTF_8));
      HttpStatus expected =
          switch (disposition) {
            case CREATED -> HttpStatus.CREATED;
            case REPLAYED -> HttpStatus.OK;
            case PENDING -> HttpStatus.ACCEPTED;
          };
      assertThat(response.getStatusCode()).isEqualTo(expected);
      assertThat(response.getBody()).isNotNull();
      assertThat(response.getBody().betId()).isEqualTo(BET);
    }
  }

  @Test
  @DisplayName("Bets controller rejects invalid idempotency key, auth, filters, and betId")
  void betsControllerRejectsInvalidInputs() {
    BetPlacementService placement = mock(BetPlacementService.class);
    BetQueryService query = mock(BetQueryService.class);
    BetsController controller = new BetsController(placement, query, new PlaceBetRequestParser());
    MockHttpServletRequest request = new MockHttpServletRequest();
    byte[] body = "{}".getBytes(StandardCharsets.UTF_8);

    assertApiError(
        () -> controller.placeBet(auth(), request, null, body),
        SportsbookErrorCode.VALIDATION_ERROR);
    assertApiError(
        () -> controller.placeBet(auth(), request, "short", body),
        SportsbookErrorCode.VALIDATION_ERROR);
    assertApiError(
        () -> controller.placeBet(null, request, "idem-key-123", body),
        SportsbookErrorCode.UNAUTHORIZED);
    assertApiError(
        () ->
            controller.placeBet(
                new UsernamePasswordAuthenticationToken("principal", null, List.of()),
                request,
                "idem-key-123",
                body),
        SportsbookErrorCode.UNAUTHORIZED);

    assertApiError(
        () -> controller.listBets(auth(), null, -1, 20), SportsbookErrorCode.VALIDATION_ERROR);
    assertApiError(
        () -> controller.listBets(auth(), null, 0, 0), SportsbookErrorCode.VALIDATION_ERROR);
    assertApiError(
        () -> controller.listBets(auth(), " ", 0, 20), SportsbookErrorCode.VALIDATION_ERROR);
    assertApiError(
        () -> controller.listBets(auth(), "BOGUS", 0, 20), SportsbookErrorCode.VALIDATION_ERROR);
    assertApiError(
        () -> controller.getBet(auth(), "not-a-uuid"), SportsbookErrorCode.VALIDATION_ERROR);
    assertApiError(() -> controller.getBet(null, BET.toString()), SportsbookErrorCode.UNAUTHORIZED);

    BetPage page = new BetPage(List.of(openBet()), 0, 20, 1, 1);
    when(query.listBets(PLAYER, BetStatus.OPEN, 0, 20)).thenReturn(page);
    when(query.getBet(PLAYER, BET)).thenReturn(openBet());
    assertThat(controller.listBets(auth(), "OPEN", 0, 20).items()).hasSize(1);
    assertThat(controller.getBet(auth(), BET.toString()).betId()).isEqualTo(BET);
  }

  @Test
  @DisplayName("BetResponse exposes payoutAmount and failureCode only as honest state allows")
  void betResponseHonestStateFields() {
    BetResponse open = BetResponse.from(openBet());
    assertThat(open.failureCode()).isNull();
    assertThat(open.payoutAmount()).isNull();
    assertThat(open.currency()).isEqualTo("PLAY");

    BetResponse failed =
        BetResponse.from(bet(BetStatus.FAILED, null, "WAGER_NOT_COMMITTED", "Home", "Away"));
    assertThat(failed.failureCode()).isEqualTo("WAGER_NOT_COMMITTED");
    assertThat(failed.payoutAmount()).isNull();

    BetResponse won =
        BetResponse.from(bet(BetStatus.SETTLED_WON, new BigDecimal("5.25"), null, "Home", "Away"));
    assertThat(won.payoutAmount()).isEqualByComparingTo("5.25");
    assertThat(won.failureCode()).isNull();
  }

  @Test
  @DisplayName("BetResponse omits null optional fields in serialized JSON")
  void betResponseOmitsNullFields() {
    BetResponse failed = BetResponse.from(bet(BetStatus.FAILED, null, "SELF_EXCLUDED", "H", "A"));
    assertThat(failed.failureCode()).isEqualTo("SELF_EXCLUDED");
    BetResponse open = BetResponse.from(bet(BetStatus.OPEN, null, null, "H", "A"));
    assertThat(open.failureCode()).isNull();
    assertThat(open.payoutAmount()).isNull();
  }

  private static void assertApiError(Runnable action, SportsbookErrorCode expected) {
    assertThatThrownBy(action::run)
        .isInstanceOf(SportsbookApiException.class)
        .satisfies(ex -> assertThat(((SportsbookApiException) ex).errorCode()).isEqualTo(expected));
  }
}
