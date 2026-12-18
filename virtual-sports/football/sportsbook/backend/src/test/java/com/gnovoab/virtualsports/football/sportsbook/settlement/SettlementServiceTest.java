package com.gnovoab.virtualsports.football.sportsbook.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

@SuppressWarnings("NullAway")
class SettlementServiceTest {

  private final SettlementOutboxRepository outbox = mock(SettlementOutboxRepository.class);
  private final SettlementService service = new SettlementService(outbox);
  private final UUID betId = UUID.randomUUID();
  private final UUID playerId = UUID.randomUUID();
  private final Instant now = Instant.parse("2026-12-17T12:00:00Z");
  private final WalletCallContext ctx = new WalletCallContext("corr", "trace", "state");

  @Test
  void enqueuePayoutBuildsDeterministicRow() {
    when(outbox.insertIfAbsent(any())).thenReturn(true);
    assertThat(service.enqueuePayout(betId, playerId, new BigDecimal("5.25"), ctx, now)).isTrue();
    ArgumentCaptor<SettlementOutboxRow> captor = ArgumentCaptor.forClass(SettlementOutboxRow.class);
    verify(outbox).insertIfAbsent(captor.capture());
    SettlementOutboxRow row = captor.getValue();
    assertThat(row.id()).isNotNull();
    assertThat(row.betId()).isEqualTo(betId);
    assertThat(row.playerId()).isEqualTo(playerId);
    assertThat(row.operation()).isEqualTo(OutboxOperation.PAYOUT);
    assertThat(row.refundReason()).isNull();
    assertThat(row.amount()).isEqualByComparingTo("5.25");
    assertThat(row.idempotencyKey()).isEqualTo("payout:" + betId);
    assertThat(row.status()).isEqualTo(OutboxStatus.PENDING);
    assertThat(row.attemptCount()).isZero();
    assertThat(row.nextAttemptAt()).isEqualTo(now);
    assertThat(row.traceParent()).isEqualTo("trace");
    assertThat(row.traceState()).isEqualTo("state");
    assertThat(row.correlationId()).isEqualTo("corr");
    assertThat(row.createdAt()).isEqualTo(now);
  }

  @Test
  void enqueueRefundCarriesReasonAndReturnValue() {
    when(outbox.insertIfAbsent(any())).thenReturn(false);
    assertThat(
            service.enqueueRefund(
                betId, playerId, new BigDecimal("2.50"), RefundReason.REJECTED_WAGER, ctx, now))
        .isFalse();
    ArgumentCaptor<SettlementOutboxRow> captor = ArgumentCaptor.forClass(SettlementOutboxRow.class);
    verify(outbox).insertIfAbsent(captor.capture());
    SettlementOutboxRow row = captor.getValue();
    assertThat(row.operation()).isEqualTo(OutboxOperation.REFUND);
    assertThat(row.refundReason()).isEqualTo(RefundReason.REJECTED_WAGER);
    assertThat(row.idempotencyKey()).isEqualTo("refund:" + betId);
    assertThat(row.amount()).isEqualByComparingTo("2.50");
  }

  @Test
  void enqueueReturnsRepositoryInsertResult() {
    when(outbox.insertIfAbsent(any())).thenReturn(true);
    assertThat(service.enqueuePayout(betId, playerId, new BigDecimal("5.25"), ctx, now)).isTrue();
    assertThat(
            service.enqueueRefund(
                betId, playerId, new BigDecimal("2.50"), RefundReason.VOID, ctx, now))
        .isTrue();
    when(outbox.insertIfAbsent(any())).thenReturn(false);
    assertThat(service.enqueuePayout(betId, playerId, new BigDecimal("5.25"), ctx, now)).isFalse();
    assertThat(
            service.enqueueRefund(
                betId, playerId, new BigDecimal("2.50"), RefundReason.VOID, ctx, now))
        .isFalse();
  }
}
