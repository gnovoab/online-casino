package com.gnovoab.virtualsports.football.sportsbook.bet.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetRow;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStateMachine;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;
import com.gnovoab.virtualsports.football.sportsbook.config.SettlementProperties;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.CompetitionControlPort;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.CompetitionControlState;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MarketSelectionRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MarketStateEvaluator;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.ReplayState;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementQueuePort;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.LookupEntry;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class ReconcileTransactionServiceTest {

  private final BetStateMachine betStateMachine = mock(BetStateMachine.class);
  private final MatchReadModelService readModel = mock(MatchReadModelService.class);
  private final CompetitionControlPort control = mock(CompetitionControlPort.class);
  private final SettlementQueuePort queue = mock(SettlementQueuePort.class);
  private final SettlementProperties props =
      new SettlementProperties(
          20,
          4,
          Duration.ofSeconds(60),
          1000,
          Duration.ofSeconds(5),
          Duration.ofSeconds(30),
          Duration.ofHours(1),
          Duration.ofHours(20),
          List.of(Duration.ofSeconds(30), Duration.ofMinutes(1)),
          Duration.ofSeconds(60),
          20);
  private final ReconcileTransactionService service =
      new ReconcileTransactionService(
          betStateMachine, readModel, new MarketStateEvaluator(), control, queue, props);
  private final UUID betId = UUID.randomUUID();
  private final UUID playerId = UUID.randomUUID();
  private final UUID selectionId = UUID.randomUUID();
  private final UUID token = UUID.randomUUID();
  private final Instant now = Instant.parse("2026-12-17T12:00:00Z");

  private BetRow bet(BetStatus status, UUID leaseToken, Instant deadline, int attempts) {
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
        null,
        null,
        null,
        null,
        null,
        deadline,
        null,
        null,
        null,
        null,
        attempts,
        "owner",
        leaseToken,
        now.plusSeconds(60),
        now,
        now);
  }

  private MatchRow match(boolean quarantined) {
    return new MatchRow(
        "vf-1",
        "league",
        "League",
        "Home",
        "Away",
        now,
        2,
        quarantined,
        quarantined ? "R" : null,
        quarantined ? now : null,
        ReplayState.NONE,
        null,
        null,
        null,
        null,
        now,
        now);
  }

  private MarketSelectionRow selection(SelectionStatus status, Instant validUntil) {
    return new MarketSelectionRow(
        selectionId,
        "vf-1",
        "1X2",
        "R",
        "HOME",
        status,
        new BigDecimal("2.10"),
        1,
        validUntil,
        2,
        now,
        now);
  }

  private LookupEntry entry() {
    return new LookupEntry(
        UUID.randomUUID(),
        "WAGER",
        new BigDecimal("2.50"),
        new BigDecimal("97.50"),
        "virtual-football",
        betId.toString());
  }

  @Test
  void claimAndHalt() {
    BetRow row = bet(BetStatus.WAGER_UNKNOWN, token, now.plusSeconds(600), 0);
    when(betStateMachine.claimReconcileCandidates(any(), any(), any(), eq(20)))
        .thenReturn(List.of(row));
    assertThat(service.claim(now, "owner")).containsExactly(row);
    BetRow noToken = bet(BetStatus.WAGER_UNKNOWN, null, now.plusSeconds(600), 0);
    assertThat(service.halt(noToken, now)).isFalse();
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.of(row));
    when(betStateMachine.markReconciliationRequiredFromReconcile(betId, token, now))
        .thenReturn(true);
    assertThat(service.halt(row, now)).isTrue();
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.empty());
    assertThat(service.halt(row, now)).isFalse();
  }

  @Test
  void resolveConfirmedOpensWhenWithinDeadlineAndLatticeOpen() {
    BetRow claimed = bet(BetStatus.WAGER_UNKNOWN, token, now.plusSeconds(600), 0);
    when(readModel.lockMatchForShare("vf-1")).thenReturn(Optional.of(match(false)));
    when(readModel.lockSelectionForShare(selectionId))
        .thenReturn(Optional.of(selection(SelectionStatus.OPEN, now.plusSeconds(60))));
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.of(claimed));
    when(readModel.resultExists(selectionId)).thenReturn(false);
    when(control.controlState("league")).thenReturn(CompetitionControlState.ACTIVE);
    when(betStateMachine.markOpenFromReconcile(eq(betId), eq(token), any(), any(), eq(now)))
        .thenReturn(true);
    assertThat(service.resolveConfirmed(claimed, entry(), WalletCallContext.empty(), now))
        .isEqualTo(ResolutionStatus.OPEN);
    verify(queue, never()).enqueueRefund(any(), any(), any(), any(), any(), any());
  }

  @Test
  void resolveConfirmedRejectsLateDebitAfterDeadlineOrBadLattice() {
    BetRow expiredDeadline = bet(BetStatus.WAGER_UNKNOWN, token, now.minusSeconds(1), 0);
    when(readModel.lockMatchForShare("vf-1")).thenReturn(Optional.of(match(false)));
    when(readModel.lockSelectionForShare(selectionId))
        .thenReturn(Optional.of(selection(SelectionStatus.OPEN, now.plusSeconds(60))));
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.of(expiredDeadline));
    when(readModel.resultExists(selectionId)).thenReturn(false);
    when(control.controlState("league")).thenReturn(CompetitionControlState.ACTIVE);
    when(betStateMachine.markRejectedRefundPendingFromReconcile(betId, token, now))
        .thenReturn(true);
    assertThat(service.resolveConfirmed(expiredDeadline, entry(), WalletCallContext.empty(), now))
        .isEqualTo(ResolutionStatus.REJECTED_REFUND_PENDING);
    verify(queue)
        .enqueueRefund(
            eq(betId),
            eq(playerId),
            eq(new BigDecimal("2.50")),
            eq(RefundReason.REJECTED_WAGER),
            any(),
            eq(now));

    // quarantined match -> reject
    BetRow within = bet(BetStatus.PENDING_WAGER, token, now.plusSeconds(60), 0);
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.of(within));
    when(readModel.lockMatchForShare("vf-1")).thenReturn(Optional.of(match(true)));
    assertThat(service.resolveConfirmed(within, entry(), WalletCallContext.empty(), now))
        .isEqualTo(ResolutionStatus.REJECTED_REFUND_PENDING);

    // result exists -> reject
    when(readModel.lockMatchForShare("vf-1")).thenReturn(Optional.of(match(false)));
    when(readModel.resultExists(selectionId)).thenReturn(true);
    assertThat(service.resolveConfirmed(within, entry(), WalletCallContext.empty(), now))
        .isEqualTo(ResolutionStatus.REJECTED_REFUND_PENDING);

    // control non-active -> reject
    when(readModel.resultExists(selectionId)).thenReturn(false);
    when(control.controlState("league")).thenReturn(CompetitionControlState.ALL_DISABLE);
    assertThat(service.resolveConfirmed(within, entry(), WalletCallContext.empty(), now))
        .isEqualTo(ResolutionStatus.REJECTED_REFUND_PENDING);

    // selection missing -> reject, guard fails -> noop
    when(control.controlState("league")).thenReturn(CompetitionControlState.ACTIVE);
    when(readModel.lockSelectionForShare(selectionId)).thenReturn(Optional.empty());
    when(betStateMachine.markRejectedRefundPendingFromReconcile(betId, token, now))
        .thenReturn(false);
    assertThat(service.resolveConfirmed(within, entry(), WalletCallContext.empty(), now))
        .isEqualTo(ResolutionStatus.NOOP);
    assertThat(service.resolveConfirmed(within, entry(), WalletCallContext.empty(), now))
        .isEqualTo(ResolutionStatus.NOOP);
  }

  @Test
  void resolveConfirmedRejectsAfterKickoffEvenWithinDeadlineAndUnexpiredOpenOdds() {
    Instant afterKickoff = now.plusSeconds(1);
    BetRow claimed = bet(BetStatus.WAGER_UNKNOWN, token, now.plusSeconds(600), 0);
    when(readModel.lockMatchForShare("vf-1")).thenReturn(Optional.of(match(false)));
    when(readModel.lockSelectionForShare(selectionId))
        .thenReturn(Optional.of(selection(SelectionStatus.OPEN, now.plusSeconds(60))));
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.of(claimed));
    when(readModel.resultExists(selectionId)).thenReturn(false);
    when(control.controlState("league")).thenReturn(CompetitionControlState.ACTIVE);
    when(betStateMachine.markRejectedRefundPendingFromReconcile(betId, token, afterKickoff))
        .thenReturn(true);
    assertThat(service.resolveConfirmed(claimed, entry(), WalletCallContext.empty(), afterKickoff))
        .isEqualTo(ResolutionStatus.REJECTED_REFUND_PENDING);
    verify(queue)
        .enqueueRefund(
            eq(betId),
            eq(playerId),
            eq(new BigDecimal("2.50")),
            eq(RefundReason.REJECTED_WAGER),
            any(),
            eq(afterKickoff));
  }

  @Test
  void resolveConfirmedNoopsOnLeaseOrStatusMismatch() {
    BetRow claimed = bet(BetStatus.WAGER_UNKNOWN, token, now.plusSeconds(600), 0);
    BetRow noToken = bet(BetStatus.WAGER_UNKNOWN, null, now.plusSeconds(600), 0);
    assertThat(service.resolveConfirmed(noToken, entry(), WalletCallContext.empty(), now))
        .isEqualTo(ResolutionStatus.NOOP);
    when(readModel.lockMatchForShare("vf-1")).thenReturn(Optional.of(match(false)));
    when(readModel.lockSelectionForShare(selectionId))
        .thenReturn(Optional.of(selection(SelectionStatus.OPEN, now.plusSeconds(60))));
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.empty());
    assertThat(service.resolveConfirmed(claimed, entry(), WalletCallContext.empty(), now))
        .isEqualTo(ResolutionStatus.NOOP);
    when(betStateMachine.lockForUpdate(betId))
        .thenReturn(Optional.of(bet(BetStatus.OPEN, token, now.plusSeconds(60), 0)));
    assertThat(service.resolveConfirmed(claimed, entry(), WalletCallContext.empty(), now))
        .isEqualTo(ResolutionStatus.NOOP);
    when(betStateMachine.lockForUpdate(betId))
        .thenReturn(
            Optional.of(bet(BetStatus.WAGER_UNKNOWN, UUID.randomUUID(), now.plusSeconds(60), 0)));
    assertThat(service.resolveConfirmed(claimed, entry(), WalletCallContext.empty(), now))
        .isEqualTo(ResolutionStatus.NOOP);
  }

  @Test
  void resolveNotFoundMarksFailedWithNoOutbox() {
    BetRow claimed = bet(BetStatus.WAGER_UNKNOWN, token, now.plusSeconds(600), 0);
    BetRow noToken = bet(BetStatus.WAGER_UNKNOWN, null, now.plusSeconds(600), 0);
    assertThat(service.resolveNotFound(noToken, now)).isEqualTo(ResolutionStatus.NOOP);
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.empty());
    assertThat(service.resolveNotFound(claimed, now)).isEqualTo(ResolutionStatus.NOOP);
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.of(claimed));
    when(betStateMachine.markFailedFromReconcile(betId, token, "WAGER_NOT_COMMITTED", now))
        .thenReturn(true);
    assertThat(service.resolveNotFound(claimed, now)).isEqualTo(ResolutionStatus.FAILED);
    when(betStateMachine.markFailedFromReconcile(betId, token, "WAGER_NOT_COMMITTED", now))
        .thenReturn(false);
    assertThat(service.resolveNotFound(claimed, now)).isEqualTo(ResolutionStatus.NOOP);
    verify(queue, never()).enqueuePayout(any(), any(), any(), any(), any());
  }

  @Test
  void rescheduleUsesBackoffScheduleWithCapAndGuards() {
    BetRow claimed0 = bet(BetStatus.WAGER_UNKNOWN, token, now.plusSeconds(600), 0);
    BetRow claimed5 = bet(BetStatus.WAGER_UNKNOWN, token, now.plusSeconds(600), 5);
    BetRow noToken = bet(BetStatus.WAGER_UNKNOWN, null, now.plusSeconds(600), 0);
    assertThat(service.reschedule(noToken, now, "E")).isEqualTo(ResolutionStatus.NOOP);
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.of(claimed0));
    when(betStateMachine.rescheduleReconcile(betId, token, now, now.plusSeconds(30), 1))
        .thenReturn(true);
    assertThat(service.reschedule(claimed0, now, "E")).isEqualTo(ResolutionStatus.RESCHEDULED);
    when(betStateMachine.rescheduleReconcile(betId, token, now, now.plusSeconds(60), 6))
        .thenReturn(false);
    assertThat(service.reschedule(claimed5, now, "E")).isEqualTo(ResolutionStatus.NOOP);
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.empty());
    assertThat(service.reschedule(claimed0, now, "E")).isEqualTo(ResolutionStatus.NOOP);
  }
}
