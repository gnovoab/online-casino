package com.gnovoab.virtualsports.football.sportsbook.bet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.bet.persistence.BetsRepository;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultValue;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementQueuePort;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class BetStateMachineTest {

  private final BetsRepository bets = mock(BetsRepository.class);
  private final SettlementQueuePort queue = mock(SettlementQueuePort.class);
  private final BetStateMachine machine = new BetStateMachine(bets, queue);
  private final Instant now = Instant.parse("2026-12-17T12:00:00Z");
  private final UUID betId = UUID.randomUUID();
  private final UUID playerId = UUID.randomUUID();
  private final UUID selectionId = UUID.randomUUID();

  private BetRow bet(UUID id, String stake, String odds) {
    return new BetRow(
        id,
        playerId,
        "vf-1",
        selectionId,
        "1X2",
        "HOME",
        new BigDecimal(stake),
        new BigDecimal(odds),
        1,
        new BigDecimal(odds),
        "key",
        "hash",
        BetStatus.OPEN,
        null,
        null,
        null,
        null,
        null,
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

  @Test
  void computesPayoutHalfUpScaleTwo() {
    assertThat(machine.computePayout(new BigDecimal("2.50"), new BigDecimal("2.10")))
        .isEqualByComparingTo("5.25");
    assertThat(machine.computePayout(new BigDecimal("3.00"), new BigDecimal("1.50")))
        .isEqualByComparingTo("4.50");
    assertThat(machine.computePayout(new BigDecimal("3.33"), new BigDecimal("1.50")))
        .isEqualByComparingTo("5.00");
    assertThat(machine.computePayout(new BigDecimal("1.00"), new BigDecimal("1.3333")))
        .isEqualByComparingTo("1.33");
  }

  @Test
  void settlesOpenBetsForWonEnqueuesOnePayoutPerBet() {
    when(bets.lockOpenForSelectionOrdered(selectionId))
        .thenReturn(List.of(bet(betId, "2.50", "2.10")));
    when(bets.markSettledFromOpen(
            eq(betId),
            eq(BetStatus.SETTLED_WIN_PAYOUT_PENDING),
            eq(new BigDecimal("5.25")),
            eq(now)))
        .thenReturn(true);
    machine.settleOpenBetsForSelection(
        selectionId, SelectionResultValue.WON, now, WalletCallContext.empty());
    verify(queue)
        .enqueuePayout(betId, playerId, new BigDecimal("5.25"), WalletCallContext.empty(), now);
  }

  @Test
  void wonNotTransitionedDoesNotEnqueue() {
    when(bets.lockOpenForSelectionOrdered(selectionId))
        .thenReturn(List.of(bet(betId, "2.50", "2.10")));
    when(bets.markSettledFromOpen(any(), any(), any(), any())).thenReturn(false);
    machine.settleOpenBetsForSelection(
        selectionId, SelectionResultValue.WON, now, WalletCallContext.empty());
    verify(queue, never()).enqueuePayout(any(), any(), any(), any(), any());
  }

  @Test
  void settlesLostWithoutAnyWalletCallOrOutbox() {
    when(bets.lockOpenForSelectionOrdered(selectionId))
        .thenReturn(List.of(bet(betId, "2.50", "2.10")));
    when(bets.markSettledFromOpen(betId, BetStatus.SETTLED_LOST, null, now)).thenReturn(true);
    machine.settleOpenBetsForSelection(
        selectionId, SelectionResultValue.LOST, now, WalletCallContext.empty());
    verify(queue, never()).enqueuePayout(any(), any(), any(), any(), any());
    verify(queue, never()).enqueueRefund(any(), any(), any(), any(), any(), any());
  }

  @Test
  void settlesVoidWithFullStakeRefundReasonVoid() {
    when(bets.lockOpenForSelectionOrdered(selectionId))
        .thenReturn(List.of(bet(betId, "2.50", "2.10")));
    when(bets.markSettledFromOpen(betId, BetStatus.SETTLED_VOID_REFUND_PENDING, null, now))
        .thenReturn(true);
    machine.settleOpenBetsForSelection(
        selectionId, SelectionResultValue.VOID, now, WalletCallContext.empty());
    verify(queue)
        .enqueueRefund(
            betId,
            playerId,
            new BigDecimal("2.50"),
            RefundReason.VOID,
            WalletCallContext.empty(),
            now);
  }

  @Test
  void voidNotTransitionedDoesNotEnqueueRefund() {
    when(bets.lockOpenForSelectionOrdered(selectionId))
        .thenReturn(List.of(bet(betId, "2.50", "2.10")));
    when(bets.markSettledFromOpen(any(), any(), any(), any())).thenReturn(false);
    machine.settleOpenBetsForSelection(
        selectionId, SelectionResultValue.VOID, now, WalletCallContext.empty());
    verify(queue, never()).enqueueRefund(any(), any(), any(), any(), any(), any());
  }

  @Test
  void guardedTransitionsReturnRepositoryResult() {
    UUID token = UUID.randomUUID();
    when(bets.markOpenFromPending(betId, token, null, null, now)).thenReturn(true);
    when(bets.markRejectedRefundPendingFromPending(betId, token, now)).thenReturn(true);
    when(bets.markRejectedRefundPendingFromFailed(betId, now)).thenReturn(true);
    when(bets.markFailedFromPending(betId, token, "X", 503, now)).thenReturn(true);
    when(bets.markFailedFromReconcile(betId, token, "X", now)).thenReturn(true);
    when(bets.markWagerUnknownFromPending(betId, token, now, now)).thenReturn(true);
    when(bets.markOpenFromReconcile(betId, token, null, null, now)).thenReturn(true);
    when(bets.markRejectedRefundPendingFromReconcile(betId, token, now)).thenReturn(true);
    when(bets.rescheduleReconcile(betId, token, now, now, 2)).thenReturn(true);
    when(bets.markReconciliationRequiredFromReconcile(betId, token, now)).thenReturn(true);
    when(bets.markReconciliationRequired(betId, now)).thenReturn(true);
    when(bets.markSettledWon(betId, now)).thenReturn(true);
    when(bets.markSettledVoid(betId, now)).thenReturn(true);
    when(bets.markRejectedRefunded(betId, now)).thenReturn(true);
    assertThat(machine.markOpenFromPending(betId, token, null, null, now)).isTrue();
    assertThat(machine.markRejectedRefundPendingFromPending(betId, token, now)).isTrue();
    assertThat(machine.markRejectedRefundPendingFromFailed(betId, now)).isTrue();
    assertThat(machine.markFailedFromPending(betId, token, "X", 503, now)).isTrue();
    assertThat(machine.markFailedFromReconcile(betId, token, "X", now)).isTrue();
    assertThat(machine.markWagerUnknownFromPending(betId, token, now, now)).isTrue();
    assertThat(machine.markOpenFromReconcile(betId, token, null, null, now)).isTrue();
    assertThat(machine.markRejectedRefundPendingFromReconcile(betId, token, now)).isTrue();
    assertThat(machine.rescheduleReconcile(betId, token, now, now, 2)).isTrue();
    assertThat(machine.markReconciliationRequiredFromReconcile(betId, token, now)).isTrue();
    assertThat(machine.markReconciliationRequired(betId, now)).isTrue();
    assertThat(machine.markSettledWon(betId, now)).isTrue();
    assertThat(machine.markSettledVoid(betId, now)).isTrue();
    assertThat(machine.markRejectedRefunded(betId, now)).isTrue();
  }

  @Test
  void delegatesReadsAndGuardedTransitions() {
    BetRow row = bet(betId, "1.00", "2.00");
    UUID token = UUID.randomUUID();
    when(bets.findByPlayerIdAndClientKey(playerId, "key")).thenReturn(Optional.of(row));
    when(bets.findById(betId)).thenReturn(Optional.of(row));
    when(bets.findByIdAndPlayerId(betId, playerId)).thenReturn(Optional.of(row));
    when(bets.lockForUpdate(betId)).thenReturn(Optional.of(row));
    when(bets.lockOpenForSelectionOrdered(selectionId)).thenReturn(List.of(row));
    when(bets.claimReconcileCandidates(now, "owner", now.plusSeconds(30), 5))
        .thenReturn(List.of(row));
    assertThat(machine.findByPlayerAndKey(playerId, "key")).contains(row);
    assertThat(machine.findById(betId)).contains(row);
    assertThat(machine.findByIdAndPlayer(betId, playerId)).contains(row);
    assertThat(machine.lockForUpdate(betId)).contains(row);
    assertThat(machine.lockOpenForSelectionOrdered(selectionId)).containsExactly(row);
    assertThat(machine.claimReconcileCandidates(now, "owner", now.plusSeconds(30), 5))
        .containsExactly(row);
    machine.insert(row);
    assertThat(machine.markOpenFromPending(betId, token, null, null, now)).isFalse();
    assertThat(machine.markRejectedRefundPendingFromPending(betId, token, now)).isFalse();
    assertThat(machine.markRejectedRefundPendingFromFailed(betId, now)).isFalse();
    assertThat(machine.markFailedFromPending(betId, token, "X", 503, now)).isFalse();
    assertThat(machine.markFailedFromReconcile(betId, token, "X", now)).isFalse();
    assertThat(machine.markWagerUnknownFromPending(betId, token, now, now)).isFalse();
    assertThat(machine.markOpenFromReconcile(betId, token, null, null, now)).isFalse();
    assertThat(machine.markRejectedRefundPendingFromReconcile(betId, token, now)).isFalse();
    assertThat(machine.rescheduleReconcile(betId, token, now, now, 2)).isFalse();
    assertThat(machine.markReconciliationRequiredFromReconcile(betId, token, now)).isFalse();
    assertThat(machine.markReconciliationRequired(betId, now)).isFalse();
    assertThat(machine.markSettledWon(betId, now)).isFalse();
    assertThat(machine.markSettledVoid(betId, now)).isFalse();
    assertThat(machine.markRejectedRefunded(betId, now)).isFalse();
    verify(bets).insert(row);
    verify(bets).markOpenFromPending(betId, token, null, null, now);
  }
}
