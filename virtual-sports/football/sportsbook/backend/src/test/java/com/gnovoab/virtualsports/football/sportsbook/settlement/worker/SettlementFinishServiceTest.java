package com.gnovoab.virtualsports.football.sportsbook.settlement.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetRow;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStateMachine;
import com.gnovoab.virtualsports.football.sportsbook.config.SettlementProperties;
import com.gnovoab.virtualsports.football.sportsbook.settlement.OutboxOperation;
import com.gnovoab.virtualsports.football.sportsbook.settlement.OutboxStatus;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementOutboxRepository;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementOutboxRow;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class SettlementFinishServiceTest {

  private final SettlementOutboxRepository outbox = mock(SettlementOutboxRepository.class);
  private final BetStateMachine betStateMachine = mock(BetStateMachine.class);
  private final OpsAlert opsAlert = mock(OpsAlert.class);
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
          List.of(Duration.ofSeconds(30)),
          Duration.ofSeconds(60),
          20);
  private final SettlementFinishService service =
      new SettlementFinishService(outbox, betStateMachine, props, opsAlert);
  private final UUID betId = UUID.randomUUID();
  private final UUID outboxId = UUID.randomUUID();
  private final UUID token = UUID.randomUUID();
  private final Instant now = Instant.parse("2026-12-17T12:00:00Z");

  private SettlementOutboxRow claimed(OutboxOperation op, RefundReason reason, int attempts) {
    return new SettlementOutboxRow(
        outboxId,
        betId,
        UUID.randomUUID(),
        op,
        reason,
        new BigDecimal("5.00"),
        "key",
        OutboxStatus.IN_FLIGHT,
        attempts,
        now,
        now.plusSeconds(60),
        "worker",
        token,
        null,
        null,
        null,
        null,
        now,
        null);
  }

  private BetRow lockedBet() {
    return mock(BetRow.class);
  }

  private SettlementOutboxRow lockedOutbox(UUID leaseToken, OutboxStatus status) {
    return lockedOutbox(leaseToken, status, 0);
  }

  private SettlementOutboxRow lockedOutbox(UUID leaseToken, OutboxStatus status, int attempts) {
    return new SettlementOutboxRow(
        outboxId,
        betId,
        UUID.randomUUID(),
        OutboxOperation.PAYOUT,
        null,
        new BigDecimal("5.00"),
        "key",
        status,
        attempts,
        now,
        now,
        "worker",
        leaseToken,
        null,
        null,
        null,
        null,
        now,
        null);
  }

  @Test
  void finishSuccessCompletesPayoutVoidAndRejectedRefundTransitions() {
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.of(lockedBet()));
    when(outbox.lockForUpdateById(outboxId))
        .thenReturn(Optional.of(lockedOutbox(token, OutboxStatus.IN_FLIGHT)));
    when(betStateMachine.markSettledWon(betId, now)).thenReturn(true);
    when(betStateMachine.markSettledVoid(betId, now)).thenReturn(true);
    when(betStateMachine.markRejectedRefunded(betId, now)).thenReturn(true);
    when(outbox.completeDone(outboxId, token, now)).thenReturn(true);
    assertThat(service.finishSuccess(claimed(OutboxOperation.PAYOUT, null, 0), now)).isTrue();
    assertThat(service.finishSuccess(claimed(OutboxOperation.REFUND, RefundReason.VOID, 0), now))
        .isTrue();
    assertThat(
            service.finishSuccess(
                claimed(OutboxOperation.REFUND, RefundReason.REJECTED_WAGER, 0), now))
        .isTrue();
    verify(betStateMachine).markSettledWon(betId, now);
    verify(betStateMachine).markSettledVoid(betId, now);
    verify(betStateMachine).markRejectedRefunded(betId, now);
  }

  @Test
  void finishSuccessHandlesMissingLeaseBetOutboxOrMismatch() {
    SettlementOutboxRow noLease =
        new SettlementOutboxRow(
            outboxId,
            betId,
            UUID.randomUUID(),
            OutboxOperation.PAYOUT,
            null,
            BigDecimal.ONE,
            "k",
            OutboxStatus.IN_FLIGHT,
            0,
            now,
            now,
            "w",
            null,
            null,
            null,
            null,
            null,
            now,
            null);
    assertThat(service.finishSuccess(noLease, now)).isFalse();
    assertThat(service.finishRetryable(noLease, "X", null, now)).isFalse();
    assertThat(service.finishTerminal(noLease, "X", now, false)).isFalse();

    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.empty());
    assertThat(service.finishSuccess(claimed(OutboxOperation.PAYOUT, null, 0), now)).isFalse();

    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.of(lockedBet()));
    when(outbox.lockForUpdateById(outboxId)).thenReturn(Optional.empty());
    assertThat(service.finishSuccess(claimed(OutboxOperation.PAYOUT, null, 0), now)).isFalse();

    when(outbox.lockForUpdateById(outboxId))
        .thenReturn(Optional.of(lockedOutbox(UUID.randomUUID(), OutboxStatus.IN_FLIGHT)));
    assertThat(service.finishSuccess(claimed(OutboxOperation.PAYOUT, null, 0), now)).isFalse();

    when(outbox.lockForUpdateById(outboxId))
        .thenReturn(Optional.of(lockedOutbox(token, OutboxStatus.DONE)));
    assertThat(service.finishSuccess(claimed(OutboxOperation.PAYOUT, null, 0), now)).isFalse();
  }

  @Test
  void finishSuccessMismatchedBetStateEscalatesToReconciliation() {
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.of(lockedBet()));
    when(outbox.lockForUpdateById(outboxId))
        .thenReturn(Optional.of(lockedOutbox(token, OutboxStatus.IN_FLIGHT)));
    when(betStateMachine.markSettledWon(betId, now)).thenReturn(false);
    assertThat(service.finishSuccess(claimed(OutboxOperation.PAYOUT, null, 0), now)).isFalse();
    verify(outbox).markReconciliationRequired(outboxId, token, "BET_STATE_MISMATCH");
    verify(betStateMachine).markReconciliationRequired(betId, now);
    verify(opsAlert).error("SETTLEMENT_BET_STATE_MISMATCH", betId.toString());
  }

  @Test
  void finishRetryableUsesRetryAfterOrExponentialBackoffCapped() {
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.of(lockedBet()));
    when(outbox.lockForUpdateById(outboxId))
        .thenReturn(Optional.of(lockedOutbox(token, OutboxStatus.IN_FLIGHT)));
    when(outbox.markRetry(any(), any(), any(), any(), any())).thenReturn(true);
    assertThat(service.finishRetryable(claimed(OutboxOperation.PAYOUT, null, 0), "E", 42, now))
        .isTrue();
    verify(outbox).markRetry(outboxId, token, now, now.plusSeconds(30), "E");
    when(outbox.lockForUpdateById(outboxId))
        .thenReturn(Optional.of(lockedOutbox(token, OutboxStatus.IN_FLIGHT)));
    assertThat(service.finishRetryable(claimed(OutboxOperation.PAYOUT, null, 0), "E", 9999, now))
        .isTrue();
    verify(outbox, org.mockito.Mockito.times(2))
        .markRetry(outboxId, token, now, now.plusSeconds(30), "E");
    when(outbox.lockForUpdateById(outboxId))
        .thenReturn(Optional.of(lockedOutbox(token, OutboxStatus.IN_FLIGHT)));
    assertThat(service.finishRetryable(claimed(OutboxOperation.PAYOUT, null, 0), "E", -5, now))
        .isTrue();
    verify(outbox).markRetry(outboxId, token, now, now.plusSeconds(5), "E");
    when(outbox.lockForUpdateById(outboxId))
        .thenReturn(Optional.of(lockedOutbox(token, OutboxStatus.IN_FLIGHT, 3)));
    assertThat(service.finishRetryable(claimed(OutboxOperation.PAYOUT, null, 3), "E", null, now))
        .isTrue();
    verify(outbox, org.mockito.Mockito.times(3))
        .markRetry(outboxId, token, now, now.plusSeconds(30), "E");
    when(outbox.lockForUpdateById(outboxId))
        .thenReturn(Optional.of(lockedOutbox(token, OutboxStatus.IN_FLIGHT)));
    when(outbox.markRetry(any(), any(), any(), any(), any())).thenReturn(true);
    assertThat(service.finishRetryable(claimed(OutboxOperation.PAYOUT, null, 0), "E", 0, now))
        .isTrue();
    verify(outbox, org.mockito.Mockito.times(2))
        .markRetry(outboxId, token, now, now.plusSeconds(5), "E");
    when(outbox.lockForUpdateById(outboxId)).thenReturn(Optional.empty());
    assertThat(service.finishRetryable(claimed(OutboxOperation.PAYOUT, null, 0), "E", null, now))
        .isFalse();
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.empty());
    assertThat(service.finishRetryable(claimed(OutboxOperation.PAYOUT, null, 0), "E", null, now))
        .isFalse();
  }

  @Test
  void finishTerminalMarksReconciliationAndAlertsWithBoundVariant() {
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.of(lockedBet()));
    when(outbox.lockForUpdateById(outboxId))
        .thenReturn(Optional.of(lockedOutbox(token, OutboxStatus.IN_FLIGHT)));
    when(outbox.markReconciliationRequired(outboxId, token, "E")).thenReturn(true);
    assertThat(service.finishTerminal(claimed(OutboxOperation.PAYOUT, null, 0), "E", now, false))
        .isTrue();
    verify(opsAlert).error("SETTLEMENT_RECONCILIATION_REQUIRED", betId.toString());
    assertThat(service.finishTerminal(claimed(OutboxOperation.PAYOUT, null, 0), "E", now, true))
        .isTrue();
    verify(opsAlert).error("SETTLEMENT_HALT_20H", betId.toString());
    verify(betStateMachine, org.mockito.Mockito.times(2)).markReconciliationRequired(betId, now);
    when(outbox.lockForUpdateById(outboxId)).thenReturn(Optional.empty());
    assertThat(service.finishTerminal(claimed(OutboxOperation.PAYOUT, null, 0), "E", now, false))
        .isFalse();
    when(betStateMachine.lockForUpdate(betId)).thenReturn(Optional.empty());
    assertThat(service.finishTerminal(claimed(OutboxOperation.PAYOUT, null, 0), "E", now, false))
        .isFalse();
    verify(opsAlert, never()).warn(any(), any());
  }
}
