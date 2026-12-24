package com.gnovoab.virtualsports.football.sportsbook.bet.placement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetRow;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStateMachine;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;
import com.gnovoab.virtualsports.football.sportsbook.bet.PlaceBetRequest;
import com.gnovoab.virtualsports.football.sportsbook.config.SettlementProperties;
import com.gnovoab.virtualsports.football.sportsbook.config.WalletProperties;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.CompetitionControlPort;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.CompetitionControlState;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MarketSelectionRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MarketStateEvaluator;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.ReplayState;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementQueuePort;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class PlacementTransactionServiceTest {

  private final MatchReadModelService readModel = mock(MatchReadModelService.class);
  private final CompetitionControlPort control = mock(CompetitionControlPort.class);
  private final BetStateMachine betStateMachine = mock(BetStateMachine.class);
  private final SettlementQueuePort queue = mock(SettlementQueuePort.class);
  private final OpsAlert opsAlert = mock(OpsAlert.class);
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
  private final WalletProperties walletProperties =
      new WalletProperties(
          URI.create("http://localhost:8080"),
          "virtual-football",
          List.of("virtual-football"),
          new WalletProperties.RateLimits(480, 480, 480, 480),
          new WalletProperties.Timeouts(
              Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(6)),
          new WalletProperties.Retry(4, Duration.ofMillis(200), Duration.ofSeconds(2)),
          Duration.ofSeconds(60),
          Duration.ofMinutes(10),
          new WalletProperties.ServiceJwt(
              "virtual-football",
              "virtual-football",
              "casino-wallet-internal",
              "kid",
              "",
              Duration.ofSeconds(60)));
  private final SettlementProperties settlementProperties =
      new SettlementProperties(
          20,
          4,
          Duration.ofSeconds(60),
          1000,
          Duration.ofSeconds(5),
          Duration.ofSeconds(900),
          Duration.ofHours(1),
          Duration.ofHours(20),
          List.of(Duration.ofSeconds(30), Duration.ofMinutes(1)),
          Duration.ofSeconds(60),
          20);
  private final PlacementTransactionService service =
      new PlacementTransactionService(
          readModel,
          control,
          new MarketStateEvaluator(),
          betStateMachine,
          queue,
          walletProperties,
          settlementProperties,
          opsAlert,
          clock);
  private final UUID playerId = UUID.randomUUID();
  private final UUID selectionId = UUID.randomUUID();
  private final UUID betId = UUID.randomUUID();
  private final UUID token = UUID.randomUUID();
  private final PlaceBetRequest request =
      new PlaceBetRequest("vf-1", "1X2", "HOME", new BigDecimal("2.50"), new BigDecimal("2.10"), 1);

  private MatchRow match(boolean quarantined) {
    return new MatchRow(
        "vf-1",
        "league",
        "League",
        "Home",
        "Away",
        Instant.parse("2026-12-17T13:30:00Z"),
        2,
        quarantined,
        quarantined ? "R" : null,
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
      SelectionStatus status, String validUntil, String odds, long version) {
    return new MarketSelectionRow(
        selectionId,
        "vf-1",
        "1X2",
        "Match Result",
        "HOME",
        status,
        new BigDecimal(odds),
        version,
        Instant.parse(validUntil),
        2,
        clock.instant(),
        clock.instant());
  }

  private MarketSelectionRow openSelection() {
    return selection(SelectionStatus.OPEN, "2026-12-17T12:06:00Z", "2.1000", 1);
  }

  private BetRow bet(BetStatus status, UUID leaseToken, Integer failureHttp) {
    return new BetRow(
        betId,
        playerId,
        "vf-1",
        selectionId,
        "1X2",
        "HOME",
        new BigDecimal("2.50"),
        new BigDecimal("2.10"),
        1,
        new BigDecimal("2.10"),
        "key",
        "hash",
        status,
        status == BetStatus.FAILED ? "SELF_EXCLUDED" : null,
        failureHttp,
        null,
        null,
        null,
        clock.instant().plus(Duration.ofMinutes(10)),
        leaseToken != null ? "placement-handler" : null,
        leaseToken,
        leaseToken != null ? clock.instant().plusSeconds(60) : null,
        null,
        0,
        null,
        null,
        null,
        clock.instant(),
        clock.instant());
  }

  private void stubValidSelection() {
    when(readModel.findMatch("vf-1")).thenReturn(Optional.of(match(false)));
    when(control.controlState("league")).thenReturn(CompetitionControlState.ACTIVE);
    when(readModel.findSelection("vf-1", "1X2", "HOME")).thenReturn(Optional.of(openSelection()));
    when(readModel.resultExists(selectionId)).thenReturn(false);
  }

  @Test
  void preCheckReplaysSamePayloadAndConflictsDifferentPayload() {
    BetRow existing = bet(BetStatus.OPEN, null, null);
    when(betStateMachine.findByPlayerAndKey(playerId, "key")).thenReturn(Optional.of(existing));
    PreCheckResult same = service.preCheckAndInsert(playerId, "key", "hash", request);
    assertThat(same).isInstanceOf(PreCheckResult.Existing.class);
    assertThatThrownBy(() -> service.preCheckAndInsert(playerId, "key", "other-hash", request))
        .isInstanceOf(SportsbookApiException.class)
        .extracting(ex -> ((SportsbookApiException) ex).errorCode())
        .isEqualTo(SportsbookErrorCode.IDEMPOTENCY_KEY_CONFLICT);
  }

  @Test
  void preCheckRejectsMissingTargetsAndCompetitionControl() {
    when(betStateMachine.findByPlayerAndKey(playerId, "key")).thenReturn(Optional.empty());
    when(readModel.findMatch("vf-1")).thenReturn(Optional.empty());
    assertError(SportsbookErrorCode.MATCH_NOT_FOUND);

    when(readModel.findMatch("vf-1")).thenReturn(Optional.of(match(false)));
    when(control.controlState("league")).thenReturn(CompetitionControlState.ODDS_DISABLE);
    assertError(SportsbookErrorCode.ODDS_SUSPENDED);

    when(control.controlState("league")).thenReturn(CompetitionControlState.ACTIVE);
    when(readModel.findSelection("vf-1", "1X2", "HOME")).thenReturn(Optional.empty());
    when(readModel.marketExists("vf-1", "1X2")).thenReturn(false);
    assertError(SportsbookErrorCode.MARKET_NOT_FOUND);
    when(readModel.marketExists("vf-1", "1X2")).thenReturn(true);
    assertError(SportsbookErrorCode.SELECTION_NOT_FOUND);
  }

  private void assertError(SportsbookErrorCode code) {
    assertThatThrownBy(() -> service.preCheckAndInsert(playerId, "key", "hash", request))
        .isInstanceOf(SportsbookApiException.class)
        .extracting(ex -> ((SportsbookApiException) ex).errorCode())
        .isEqualTo(code);
  }

  @Test
  void preCheckFailClosedLatticePrecedence() {
    when(betStateMachine.findByPlayerAndKey(playerId, "key")).thenReturn(Optional.empty());
    when(readModel.findMatch("vf-1")).thenReturn(Optional.of(match(true)));
    when(control.controlState("league")).thenReturn(CompetitionControlState.ACTIVE);
    when(readModel.findSelection("vf-1", "1X2", "HOME"))
        .thenReturn(
            Optional.of(selection(SelectionStatus.SUSPENDED, "2026-12-17T11:00:00Z", "2.10", 1)));
    when(readModel.resultExists(selectionId)).thenReturn(true);
    assertError(SportsbookErrorCode.MATCH_QUARANTINED);

    when(readModel.findMatch("vf-1")).thenReturn(Optional.of(match(false)));
    assertError(SportsbookErrorCode.RESULT_CLOSED);

    when(readModel.resultExists(selectionId)).thenReturn(false);
    assertError(SportsbookErrorCode.ODDS_SUSPENDED);

    when(readModel.findSelection("vf-1", "1X2", "HOME"))
        .thenReturn(
            Optional.of(selection(SelectionStatus.OPEN, "2026-12-17T11:00:00Z", "2.10", 1)));
    assertError(SportsbookErrorCode.ODDS_EXPIRED);

    when(readModel.findSelection("vf-1", "1X2", "HOME"))
        .thenReturn(
            Optional.of(selection(SelectionStatus.OPEN, "2026-12-17T12:06:00Z", "2.2000", 1)));
    assertError(SportsbookErrorCode.ODDS_MISMATCH);
    PlaceBetRequest wrongVersion =
        new PlaceBetRequest(
            "vf-1", "1X2", "HOME", new BigDecimal("2.50"), new BigDecimal("2.10"), 2);
    assertThatThrownBy(() -> service.preCheckAndInsert(playerId, "key", "hash", wrongVersion))
        .isInstanceOf(SportsbookApiException.class)
        .extracting(ex -> ((SportsbookApiException) ex).errorCode())
        .isEqualTo(SportsbookErrorCode.ODDS_MISMATCH);
  }

  @Test
  void preCheckAndFinalizeRejectAfterKickoffEvenWithUnexpiredOpenOdds() {
    clock.set(Instant.parse("2026-12-17T13:30:01Z"));
    when(betStateMachine.findByPlayerAndKey(playerId, "key")).thenReturn(Optional.empty());
    stubValidSelection();
    MarketSelectionRow unexpired =
        selection(SelectionStatus.OPEN, "2026-12-17T13:31:00Z", "2.1000", 1);
    when(readModel.findSelection("vf-1", "1X2", "HOME")).thenReturn(Optional.of(unexpired));
    assertError(SportsbookErrorCode.ODDS_EXPIRED);

    BetRow pending = bet(BetStatus.PENDING_WAGER, token, null);
    when(betStateMachine.findById(betId)).thenReturn(Optional.of(pending));
    when(readModel.lockMatchForShare("vf-1")).thenReturn(Optional.of(match(false)));
    when(readModel.lockSelectionForShare(selectionId)).thenReturn(Optional.of(unexpired));
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.of(pending));
    when(betStateMachine.markRejectedRefundPendingFromPending(betId, token, clock.instant()))
        .thenReturn(true);
    assertThat(
            service
                .finalizeConfirmedWager(
                    betId, token, UUID.randomUUID(), null, WalletCallContext.empty())
                .status())
        .isEqualTo(BetStatus.REJECTED_REFUND_PENDING);
    verify(queue)
        .enqueueRefund(
            eq(betId),
            eq(playerId),
            eq(new BigDecimal("2.50")),
            eq(RefundReason.REJECTED_WAGER),
            any(),
            eq(clock.instant()));
  }

  @Test
  void preCheckInsertsPendingWagerWithLeasesAndAcceptance() {
    when(betStateMachine.findByPlayerAndKey(playerId, "key")).thenReturn(Optional.empty());
    stubValidSelection();
    PreCheckResult result = service.preCheckAndInsert(playerId, "key", "hash", request);
    PreCheckResult.Created created = (PreCheckResult.Created) result;
    assertThat(created.placementToken()).isNotNull();
    BetRow bet = created.bet();
    assertThat(bet.status()).isEqualTo(BetStatus.PENDING_WAGER);
    assertThat(bet.playerId()).isEqualTo(playerId);
    assertThat(bet.selectionId()).isEqualTo(selectionId);
    assertThat(bet.stake()).isEqualByComparingTo("2.50");
    assertThat(bet.acceptedOdds()).isEqualByComparingTo("2.10");
    assertThat(bet.oddsVersion()).isEqualTo(1);
    assertThat(bet.placementLeaseToken()).isEqualTo(created.placementToken());
    assertThat(bet.placementLeaseExpiresAt()).isEqualTo(clock.instant().plusSeconds(60));
    assertThat(bet.finalizeDeadline()).isEqualTo(clock.instant().plus(Duration.ofMinutes(10)));
    assertThat(bet.createdAt()).isEqualTo(clock.instant());
    verify(betStateMachine).insert(bet);
  }

  @Test
  void finalizeMarksOpenWhenStillEligible() {
    when(betStateMachine.findById(betId))
        .thenReturn(Optional.of(bet(BetStatus.PENDING_WAGER, token, null)));
    when(readModel.lockMatchForShare("vf-1")).thenReturn(Optional.of(match(false)));
    when(readModel.lockSelectionForShare(selectionId)).thenReturn(Optional.of(openSelection()));
    when(betStateMachine.lockForUpdate(betId))
        .thenReturn(Optional.of(bet(BetStatus.PENDING_WAGER, token, null)));
    when(readModel.resultExists(selectionId)).thenReturn(false);
    when(control.controlState("league")).thenReturn(CompetitionControlState.ACTIVE);
    UUID wagerTx = UUID.randomUUID();
    when(betStateMachine.markOpenFromPending(
            betId, token, wagerTx, new BigDecimal("97.50"), clock.instant()))
        .thenReturn(true);
    FinalizeStatus status =
        service.finalizeConfirmedWager(
            betId, token, wagerTx, new BigDecimal("97.50"), WalletCallContext.empty());
    assertThat(status.status()).isEqualTo(BetStatus.OPEN);
  }

  @Test
  void finalizeRejectsWithRefundWhenBarrierFailsOrTokenMismatch() {
    UUID wagerTx = UUID.randomUUID();
    when(betStateMachine.findById(betId))
        .thenReturn(Optional.of(bet(BetStatus.PENDING_WAGER, token, null)));
    when(readModel.lockMatchForShare("vf-1")).thenReturn(Optional.of(match(true)));
    when(readModel.lockSelectionForShare(selectionId)).thenReturn(Optional.of(openSelection()));
    when(betStateMachine.lockForUpdate(betId))
        .thenReturn(Optional.of(bet(BetStatus.PENDING_WAGER, token, null)));
    when(readModel.resultExists(selectionId)).thenReturn(false);
    when(control.controlState("league")).thenReturn(CompetitionControlState.ACTIVE);
    when(betStateMachine.markRejectedRefundPendingFromPending(betId, token, clock.instant()))
        .thenReturn(true);
    FinalizeStatus status =
        service.finalizeConfirmedWager(betId, token, wagerTx, null, WalletCallContext.empty());
    assertThat(status.status()).isEqualTo(BetStatus.REJECTED_REFUND_PENDING);
    verify(queue)
        .enqueueRefund(
            eq(betId),
            eq(playerId),
            eq(new BigDecimal("2.50")),
            eq(RefundReason.REJECTED_WAGER),
            any(),
            eq(clock.instant()));

    // missing match -> reject
    when(readModel.lockMatchForShare("vf-1")).thenReturn(Optional.empty());
    when(betStateMachine.lockForUpdate(betId))
        .thenReturn(Optional.of(bet(BetStatus.PENDING_WAGER, token, null)));
    assertThat(
            service
                .finalizeConfirmedWager(betId, token, wagerTx, null, WalletCallContext.empty())
                .status())
        .isEqualTo(BetStatus.REJECTED_REFUND_PENDING);

    // non-active control -> reject
    when(readModel.lockMatchForShare("vf-1")).thenReturn(Optional.of(match(false)));
    when(control.controlState("league")).thenReturn(CompetitionControlState.ALL_DISABLE);
    when(betStateMachine.lockForUpdate(betId))
        .thenReturn(Optional.of(bet(BetStatus.PENDING_WAGER, token, null)));
    assertThat(
            service
                .finalizeConfirmedWager(betId, token, wagerTx, null, WalletCallContext.empty())
                .status())
        .isEqualTo(BetStatus.REJECTED_REFUND_PENDING);

    // token mismatch -> reconciliation required
    when(control.controlState("league")).thenReturn(CompetitionControlState.ACTIVE);
    when(betStateMachine.lockForUpdate(betId))
        .thenReturn(Optional.of(bet(BetStatus.PENDING_WAGER, UUID.randomUUID(), null)));
    assertThat(
            service
                .finalizeConfirmedWager(betId, token, wagerTx, null, WalletCallContext.empty())
                .status())
        .isEqualTo(BetStatus.RECONCILIATION_REQUIRED);
    verify(betStateMachine).markReconciliationRequired(betId, clock.instant());
    verify(opsAlert).error("PLACEMENT_CONFIRMED_AFTER_STATUS_CHANGE", betId.toString());

    // guard fails -> reconciliation required
    when(betStateMachine.lockForUpdate(betId))
        .thenReturn(Optional.of(bet(BetStatus.PENDING_WAGER, token, null)));
    when(betStateMachine.markRejectedRefundPendingFromPending(betId, token, clock.instant()))
        .thenReturn(false);
    assertThat(
            service
                .finalizeConfirmedWager(betId, token, wagerTx, null, WalletCallContext.empty())
                .status())
        .isEqualTo(BetStatus.RECONCILIATION_REQUIRED);

    // open guard fails -> reconciliation required
    when(readModel.lockMatchForShare("vf-1")).thenReturn(Optional.of(match(false)));
    when(betStateMachine.lockForUpdate(betId))
        .thenReturn(Optional.of(bet(BetStatus.PENDING_WAGER, token, null)));
    when(control.controlState("league")).thenReturn(CompetitionControlState.ACTIVE);
    when(betStateMachine.markOpenFromPending(
            eq(betId), eq(token), any(), any(), eq(clock.instant())))
        .thenReturn(false);
    assertThat(
            service
                .finalizeConfirmedWager(betId, token, wagerTx, null, WalletCallContext.empty())
                .status())
        .isEqualTo(BetStatus.RECONCILIATION_REQUIRED);
  }

  @Test
  void finalizeConfirmedAfterFailedRoutesToRefundOnce() {
    when(betStateMachine.findById(betId)).thenReturn(Optional.of(bet(BetStatus.FAILED, null, 403)));
    when(readModel.lockMatchForShare("vf-1")).thenReturn(Optional.of(match(false)));
    when(readModel.lockSelectionForShare(selectionId)).thenReturn(Optional.of(openSelection()));
    when(betStateMachine.lockForUpdate(betId))
        .thenReturn(Optional.of(bet(BetStatus.FAILED, null, 403)));
    when(betStateMachine.markRejectedRefundPendingFromFailed(betId, clock.instant()))
        .thenReturn(true);
    FinalizeStatus status =
        service.finalizeConfirmedWager(
            betId, token, UUID.randomUUID(), null, WalletCallContext.empty());
    assertThat(status.status()).isEqualTo(BetStatus.REJECTED_REFUND_PENDING);
    verify(queue)
        .enqueueRefund(
            eq(betId),
            eq(playerId),
            eq(new BigDecimal("2.50")),
            eq(RefundReason.REJECTED_WAGER),
            any(),
            eq(clock.instant()));
    // guard fails rereads current status
    when(betStateMachine.markRejectedRefundPendingFromFailed(betId, clock.instant()))
        .thenReturn(false);
    when(betStateMachine.findById(betId))
        .thenReturn(Optional.of(bet(BetStatus.REJECTED_REFUNDED, null, null)));
    assertThat(
            service
                .finalizeConfirmedWager(
                    betId, token, UUID.randomUUID(), null, WalletCallContext.empty())
                .status())
        .isEqualTo(BetStatus.REJECTED_REFUNDED);
  }

  @Test
  void finalizeIdempotentAndUnexpectedStatuses() {
    when(readModel.lockMatchForShare("vf-1")).thenReturn(Optional.of(match(false)));
    when(readModel.lockSelectionForShare(selectionId)).thenReturn(Optional.of(openSelection()));
    when(betStateMachine.findById(betId)).thenReturn(Optional.of(bet(BetStatus.OPEN, null, null)));
    for (BetStatus status :
        List.of(
            BetStatus.OPEN,
            BetStatus.REJECTED_REFUND_PENDING,
            BetStatus.REJECTED_REFUNDED,
            BetStatus.SETTLED_WIN_PAYOUT_PENDING,
            BetStatus.SETTLED_WON,
            BetStatus.SETTLED_LOST,
            BetStatus.SETTLED_VOID_REFUND_PENDING,
            BetStatus.SETTLED_VOID)) {
      when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.of(bet(status, null, null)));
      assertThat(
              service
                  .finalizeConfirmedWager(betId, token, null, null, WalletCallContext.empty())
                  .status())
          .isEqualTo(status);
    }
    for (BetStatus status : List.of(BetStatus.RECONCILIATION_REQUIRED, BetStatus.WAGER_UNKNOWN)) {
      when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.of(bet(status, null, null)));
      assertThat(
              service
                  .finalizeConfirmedWager(betId, token, null, null, WalletCallContext.empty())
                  .status())
          .isEqualTo(BetStatus.RECONCILIATION_REQUIRED);
    }
    when(betStateMachine.findById(betId)).thenReturn(Optional.empty());
    assertThatThrownBy(() ->
            service.finalizeConfirmedWager(betId, token, null, null, WalletCallContext.empty()))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void markFailedAndWagerUnknownUseGuardsAndConfiguredBackoff() {
    when(betStateMachine.lockForUpdate(betId))
        .thenReturn(Optional.of(bet(BetStatus.PENDING_WAGER, token, null)));
    when(betStateMachine.markFailedFromPending(betId, token, "SELF_EXCLUDED", 403, clock.instant()))
        .thenReturn(true);
    assertThat(service.markFailedFromPending(betId, token, "SELF_EXCLUDED", 403)).isTrue();
    when(betStateMachine.markWagerUnknownFromPending(
            betId, token, clock.instant(), clock.instant().plusSeconds(30)))
        .thenReturn(true);
    assertThat(service.markWagerUnknownFromPending(betId, token)).isTrue();
    verify(betStateMachine, org.mockito.Mockito.times(2)).lockForUpdate(betId);
    verify(betStateMachine, never())
        .markFailedFromPending(eq(betId), eq(token), eq("X"), any(), any());
  }
}
