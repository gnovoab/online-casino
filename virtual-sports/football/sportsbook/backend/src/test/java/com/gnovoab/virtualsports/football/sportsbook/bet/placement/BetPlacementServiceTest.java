package com.gnovoab.virtualsports.football.sportsbook.bet.placement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetQueryService;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetRow;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStateMachine;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetView;
import com.gnovoab.virtualsports.football.sportsbook.bet.PlaceBetRequest;
import com.gnovoab.virtualsports.football.sportsbook.bet.PlacementDisposition;
import com.gnovoab.virtualsports.football.sportsbook.bet.PlacementResult;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WagerOutcome;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletWagerPort;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

@SuppressWarnings("NullAway")
class BetPlacementServiceTest {

  private final PlacementTransactionService tx = mock(PlacementTransactionService.class);
  private final BetStateMachine machine = mock(BetStateMachine.class);
  private final WalletWagerPort wagerPort = mock(WalletWagerPort.class);
  private final BetQueryService query = mock(BetQueryService.class);
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
  private final BetPlacementService service =
      new BetPlacementService(tx, machine, wagerPort, query, clock);
  private final UUID playerId = UUID.randomUUID();
  private final UUID betId = UUID.randomUUID();
  private final UUID token = UUID.randomUUID();
  private final PlaceBetRequest request =
      new PlaceBetRequest("vf-1", "1X2", "HOME", new BigDecimal("2.50"), new BigDecimal("2.10"), 1);
  private final BetView view =
      new BetView(
          betId,
          BetStatus.OPEN,
          "PLAY",
          "vf-1",
          "1X2",
          "HOME",
          new BigDecimal("2.50"),
          "2.1",
          1,
          null,
          null,
          "Home",
          "Away",
          clock.instant(),
          clock.instant(),
          clock.instant());

  private BetRow bet(BetStatus status, String failureCode, Integer failureHttp) {
    return new BetRow(
        betId,
        playerId,
        "vf-1",
        UUID.randomUUID(),
        "1X2",
        "HOME",
        new BigDecimal("2.50"),
        new BigDecimal("2.10"),
        1,
        new BigDecimal("2.10"),
        "key",
        "hash",
        status,
        failureCode,
        failureHttp,
        null,
        null,
        null,
        clock.instant().plusSeconds(600),
        "o",
        token,
        clock.instant().plusSeconds(60),
        null,
        0,
        null,
        null,
        null,
        clock.instant(),
        clock.instant());
  }

  @Test
  void requestHashIsCanonicalAndStableAcrossDecimalFormatting() {
    String hash = BetPlacementService.requestHash(request);
    assertThat(hash).hasSize(64).matches("[0-9a-f]{64}");
    PlaceBetRequest equivalent =
        new PlaceBetRequest(
            "vf-1", "1X2", "HOME", new BigDecimal("2.5"), new BigDecimal("2.1000"), 1);
    assertThat(BetPlacementService.requestHash(equivalent)).isEqualTo(hash);
    PlaceBetRequest different =
        new PlaceBetRequest(
            "vf-1", "1X2", "AWAY", new BigDecimal("2.50"), new BigDecimal("2.10"), 1);
    assertThat(BetPlacementService.requestHash(different)).isNotEqualTo(hash);
  }

  @Test
  void replayExistingNonFailedAndSweeperDerivedFailed() {
    BetRow open = bet(BetStatus.OPEN, null, null);
    when(tx.preCheckAndInsert(eq(playerId), eq("key"), any(), eq(request)))
        .thenReturn(new PreCheckResult.Existing(open));
    when(query.getBet(playerId, betId)).thenReturn(view);
    PlacementResult result = service.place(playerId, "key", request, WalletCallContext.empty());
    assertThat(result.disposition()).isEqualTo(PlacementDisposition.REPLAYED);
    assertThat(result.bet()).isSameAs(view);
    verify(wagerPort, never()).wager(any(), any(), any(), any());

    BetRow sweeperFailed = bet(BetStatus.FAILED, "WAGER_NOT_COMMITTED", null);
    when(tx.preCheckAndInsert(eq(playerId), eq("key"), any(), eq(request)))
        .thenReturn(new PreCheckResult.Existing(sweeperFailed));
    assertThat(service.place(playerId, "key", request, WalletCallContext.empty()).disposition())
        .isEqualTo(PlacementDisposition.REPLAYED);
  }

  @Test
  void replayPersistedFailedWithHttpStatusReturnsPersistedMappedError() {
    assertPersistedError("SELF_EXCLUDED", 403, SportsbookErrorCode.SELF_EXCLUDED);
    assertPersistedError("INSUFFICIENT_FUNDS", 422, SportsbookErrorCode.INSUFFICIENT_FUNDS);
    assertPersistedError("WAGER_REJECTED", 422, SportsbookErrorCode.WAGER_REJECTED);
    assertPersistedError("SERVICE_UNAVAILABLE", 503, SportsbookErrorCode.SERVICE_UNAVAILABLE);
    assertPersistedError("UNKNOWN", 403, SportsbookErrorCode.SELF_EXCLUDED);
    assertPersistedError("UNKNOWN", 503, SportsbookErrorCode.SERVICE_UNAVAILABLE);
    assertPersistedError("UNKNOWN", 400, SportsbookErrorCode.WAGER_REJECTED);
    assertPersistedError(null, 422, SportsbookErrorCode.WAGER_REJECTED);
  }

  private void assertPersistedError(String code, int http, SportsbookErrorCode expected) {
    when(tx.preCheckAndInsert(eq(playerId), eq("key"), any(), eq(request)))
        .thenReturn(new PreCheckResult.Existing(bet(BetStatus.FAILED, code, http)));
    assertThatThrownBy(() -> service.place(playerId, "key", request, WalletCallContext.empty()))
        .isInstanceOf(SportsbookApiException.class)
        .extracting(ex -> ((SportsbookApiException) ex).errorCode())
        .isEqualTo(expected);
  }

  @Test
  void duplicateInsertRaceRereadsWinnerAndReplays() {
    when(tx.preCheckAndInsert(eq(playerId), eq("key"), any(), eq(request)))
        .thenThrow(new DuplicateKeyException("dup"));
    when(machine.findByPlayerAndKey(playerId, "key"))
        .thenReturn(Optional.of(bet(BetStatus.PENDING_WAGER, null, null)));
    when(query.getBet(playerId, betId)).thenReturn(view);
    PlacementResult result = service.place(playerId, "key", request, WalletCallContext.empty());
    assertThat(result.disposition()).isEqualTo(PlacementDisposition.REPLAYED);
    verify(wagerPort, never()).wager(any(), any(), any(), any());

    when(machine.findByPlayerAndKey(playerId, "key")).thenReturn(Optional.empty());
    assertThatThrownBy(() -> service.place(playerId, "key", request, WalletCallContext.empty()))
        .isInstanceOf(DuplicateKeyException.class);
  }

  @Test
  void newBetConfirmedFinalizesToOpenOrPending() {
    BetRow pending = bet(BetStatus.PENDING_WAGER, null, null);
    when(tx.preCheckAndInsert(eq(playerId), eq("key"), any(), eq(request)))
        .thenReturn(new PreCheckResult.Created(pending, token));
    when(wagerPort.wager(playerId, betId, new BigDecimal("2.50"), WalletCallContext.empty()))
        .thenReturn(new WagerOutcome.Confirmed(UUID.randomUUID(), new BigDecimal("97.50")));
    when(tx.finalizeConfirmedWager(eq(betId), eq(token), any(), any(), any()))
        .thenReturn(new FinalizeStatus(BetStatus.OPEN));
    when(query.getBet(playerId, betId)).thenReturn(view);
    PlacementResult created = service.place(playerId, "key", request, WalletCallContext.empty());
    assertThat(created.disposition()).isEqualTo(PlacementDisposition.CREATED);

    when(tx.finalizeConfirmedWager(eq(betId), eq(token), any(), any(), any()))
        .thenReturn(new FinalizeStatus(BetStatus.REJECTED_REFUND_PENDING));
    assertThat(service.place(playerId, "key", request, WalletCallContext.empty()).disposition())
        .isEqualTo(PlacementDisposition.PENDING);
  }

  @Test
  void newBetWalletRejectedPersistsFailedAndThrowsMappedError() {
    BetRow pending = bet(BetStatus.PENDING_WAGER, null, null);
    when(tx.preCheckAndInsert(eq(playerId), eq("key"), any(), eq(request)))
        .thenReturn(new PreCheckResult.Created(pending, token));
    when(wagerPort.wager(playerId, betId, new BigDecimal("2.50"), WalletCallContext.empty()))
        .thenReturn(
            new WagerOutcome.Rejected("SELF_EXCLUDED", 403, SportsbookErrorCode.SELF_EXCLUDED));
    when(tx.markFailedFromPending(betId, token, "SELF_EXCLUDED", 403)).thenReturn(true);
    assertThatThrownBy(() -> service.place(playerId, "key", request, WalletCallContext.empty()))
        .isInstanceOf(SportsbookApiException.class)
        .extracting(ex -> ((SportsbookApiException) ex).errorCode())
        .isEqualTo(SportsbookErrorCode.SELF_EXCLUDED);

    // not persisted: reread FAILED with persisted status mapping
    when(tx.markFailedFromPending(betId, token, "SELF_EXCLUDED", 403)).thenReturn(false);
    when(machine.findById(betId))
        .thenReturn(Optional.of(bet(BetStatus.FAILED, "SERVICE_UNAVAILABLE", 503)));
    assertThatThrownBy(() -> service.place(playerId, "key", request, WalletCallContext.empty()))
        .isInstanceOf(SportsbookApiException.class)
        .extracting(ex -> ((SportsbookApiException) ex).errorCode())
        .isEqualTo(SportsbookErrorCode.SERVICE_UNAVAILABLE);

    // not persisted and current state non-failed -> honest pending view
    when(machine.findById(betId))
        .thenReturn(Optional.of(bet(BetStatus.REJECTED_REFUND_PENDING, null, null)));
    when(query.getBet(playerId, betId)).thenReturn(view);
    assertThat(service.place(playerId, "key", request, WalletCallContext.empty()).disposition())
        .isEqualTo(PlacementDisposition.PENDING);
  }

  @Test
  void newBetAmbiguousBecomesWagerUnknownUnlessConcurrentFailure() {
    BetRow pending = bet(BetStatus.PENDING_WAGER, null, null);
    when(tx.preCheckAndInsert(eq(playerId), eq("key"), any(), eq(request)))
        .thenReturn(new PreCheckResult.Created(pending, token));
    when(wagerPort.wager(playerId, betId, new BigDecimal("2.50"), WalletCallContext.empty()))
        .thenReturn(new WagerOutcome.Ambiguous("WAGER_AMBIGUOUS"));
    when(tx.markWagerUnknownFromPending(betId, token)).thenReturn(true);
    when(query.getBet(playerId, betId)).thenReturn(view);
    assertThat(service.place(playerId, "key", request, WalletCallContext.empty()).disposition())
        .isEqualTo(PlacementDisposition.PENDING);

    when(tx.markWagerUnknownFromPending(betId, token)).thenReturn(false);
    when(machine.findById(betId))
        .thenReturn(Optional.of(bet(BetStatus.FAILED, "WAGER_REJECTED", 422)));
    assertThatThrownBy(() -> service.place(playerId, "key", request, WalletCallContext.empty()))
        .isInstanceOf(SportsbookApiException.class)
        .extracting(ex -> ((SportsbookApiException) ex).errorCode())
        .isEqualTo(SportsbookErrorCode.WAGER_REJECTED);

    when(machine.findById(betId)).thenReturn(Optional.of(bet(BetStatus.WAGER_UNKNOWN, null, null)));
    when(query.getBet(playerId, betId)).thenReturn(view);
    assertThat(service.place(playerId, "key", request, WalletCallContext.empty()).disposition())
        .isEqualTo(PlacementDisposition.PENDING);
  }

  @Test
  void persistedFailureFallsBackForUnknownCodesAndStatuses() {
    when(tx.preCheckAndInsert(eq(playerId), eq("key"), any(), eq(request)))
        .thenReturn(new PreCheckResult.Existing(bet(BetStatus.FAILED, "VALIDATION_ERROR", 422)));
    assertThatThrownBy(() -> service.place(playerId, "key", request, WalletCallContext.empty()))
        .isInstanceOf(SportsbookApiException.class)
        .extracting(ex -> ((SportsbookApiException) ex).errorCode())
        .isEqualTo(SportsbookErrorCode.WAGER_REJECTED);
    // handleRejected fallback path with persisted FAILED but null http status
    BetRow pending = bet(BetStatus.PENDING_WAGER, null, null);
    when(tx.preCheckAndInsert(eq(playerId), eq("key2"), any(), eq(request)))
        .thenReturn(new PreCheckResult.Created(pending, token));
    when(wagerPort.wager(playerId, betId, new BigDecimal("2.50"), WalletCallContext.empty()))
        .thenReturn(new WagerOutcome.Rejected("X", 422, SportsbookErrorCode.WAGER_REJECTED));
    when(tx.markFailedFromPending(betId, token, "X", 422)).thenReturn(false);
    when(machine.findById(betId)).thenReturn(Optional.of(bet(BetStatus.FAILED, null, null)));
    assertThatThrownBy(() -> service.place(playerId, "key2", request, WalletCallContext.empty()))
        .isInstanceOf(SportsbookApiException.class)
        .extracting(ex -> ((SportsbookApiException) ex).errorCode())
        .isEqualTo(SportsbookErrorCode.WAGER_REJECTED);
    assertThat(service.now()).isEqualTo(clock.instant());
  }
}
