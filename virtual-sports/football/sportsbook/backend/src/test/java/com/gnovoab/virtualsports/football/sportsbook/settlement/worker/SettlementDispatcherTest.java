package com.gnovoab.virtualsports.football.sportsbook.settlement.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.config.SettlementProperties;
import com.gnovoab.virtualsports.football.sportsbook.settlement.OutboxOperation;
import com.gnovoab.virtualsports.football.sportsbook.settlement.OutboxStatus;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementOutboxRow;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCreditOutcome;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletPayoutPort;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletRefundPort;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class SettlementDispatcherTest {

  private final SettlementClaimService claim = mock(SettlementClaimService.class);
  private final SettlementFinishService finish = mock(SettlementFinishService.class);
  private final WalletPayoutPort payout = mock(WalletPayoutPort.class);
  private final WalletRefundPort refund = mock(WalletRefundPort.class);
  private final OpsAlert opsAlert = mock(OpsAlert.class);
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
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
  private final SettlementDispatcher dispatcher =
      new SettlementDispatcher(claim, finish, payout, refund, props, clock, opsAlert, true);
  private final UUID betId = UUID.randomUUID();
  private final UUID playerId = UUID.randomUUID();
  private final UUID token = UUID.randomUUID();

  private SettlementOutboxRow row(OutboxOperation op, RefundReason reason, Instant createdAt) {
    return new SettlementOutboxRow(
        UUID.randomUUID(),
        betId,
        playerId,
        op,
        reason,
        new BigDecimal("5.25"),
        "key",
        OutboxStatus.IN_FLIGHT,
        0,
        createdAt,
        clock.instant().plusSeconds(60),
        "worker",
        token,
        null,
        "trace",
        "state",
        "corr",
        createdAt,
        null);
  }

  @Test
  void emptyBatchReturnsZero() {
    when(claim.claimDue(any(), any())).thenReturn(List.of());
    assertThat(dispatcher.dispatchOnce()).isZero();
    verify(payout, never()).payout(any(), any(), any(), any());
  }

  @Test
  void payoutSuccessAndRefundSuccessFinish() {
    Instant created = clock.instant();
    SettlementOutboxRow payoutRow = row(OutboxOperation.PAYOUT, null, created);
    SettlementOutboxRow refundRow = row(OutboxOperation.REFUND, RefundReason.VOID, created);
    when(claim.claimDue(any(), any())).thenReturn(List.of(payoutRow, refundRow));
    when(payout.payout(eq(playerId), eq(betId), eq(new BigDecimal("5.25")), any()))
        .thenReturn(new WalletCreditOutcome.Succeeded(UUID.randomUUID(), new BigDecimal("10.00")));
    when(refund.refund(
            eq(playerId), eq(betId), eq(new BigDecimal("5.25")), eq(RefundReason.VOID), any()))
        .thenReturn(new WalletCreditOutcome.Succeeded(UUID.randomUUID(), new BigDecimal("10.00")));
    assertThat(dispatcher.dispatchOnce()).isEqualTo(2);
    verify(finish).finishSuccess(payoutRow, clock.instant());
    verify(finish).finishSuccess(refundRow, clock.instant());
    verify(finish, never()).finishTerminal(any(), any(), any(), anyBoolean());
  }

  @Test
  void retryableHonorsRetryAfterAndWarnsAtOneHour() {
    Instant old = clock.instant().minus(Duration.ofHours(1));
    SettlementOutboxRow payoutRow = row(OutboxOperation.PAYOUT, null, old);
    when(claim.claimDue(any(), any())).thenReturn(List.of(payoutRow));
    when(payout.payout(any(), any(), any(), any()))
        .thenReturn(new WalletCreditOutcome.Retryable("RATE_LIMIT_EXCEEDED", 12));
    dispatcher.dispatchOnce();
    verify(opsAlert).warn("SETTLEMENT_AGE_WARN", betId.toString());
    verify(finish).finishRetryable(payoutRow, "RATE_LIMIT_EXCEEDED", 12, clock.instant());

    when(payout.payout(any(), any(), any(), any()))
        .thenReturn(new WalletCreditOutcome.Retryable(null, null));
    dispatcher.dispatchOnce();
    verify(finish).finishRetryable(payoutRow, "WALLET_RETRYABLE", null, clock.instant());
  }

  @Test
  void haltBefore20HoursStopsBeforeHttp() {
    Instant old = clock.instant().minus(Duration.ofHours(20));
    SettlementOutboxRow payoutRow = row(OutboxOperation.PAYOUT, null, old);
    when(claim.claimDue(any(), any())).thenReturn(List.of(payoutRow));
    dispatcher.dispatchOnce();
    verify(finish).finishTerminal(payoutRow, "RETRY_HALTED_20H", clock.instant(), true);
    verify(payout, never()).payout(any(), any(), any(), any());
  }

  @Test
  void haltBefore20HoursAlsoAppliesToRetryableOutcome() {
    Instant created = clock.instant().minus(Duration.ofHours(19));
    SettlementOutboxRow payoutRow = row(OutboxOperation.PAYOUT, null, created);
    when(claim.claimDue(any(), any())).thenReturn(List.of(payoutRow));
    when(payout.payout(any(), any(), any(), any()))
        .thenReturn(new WalletCreditOutcome.Retryable("WALLET_UNAVAILABLE", null));
    Instant twentyHoursLater = clock.instant().plus(Duration.ofHours(2));
    when(payout.payout(any(), any(), any(), any()))
        .thenAnswer(invocation -> {
          clock.set(twentyHoursLater);
          return new WalletCreditOutcome.Retryable("WALLET_UNAVAILABLE", null);
        });
    dispatcher.dispatchOnce();
    verify(finish)
        .finishTerminal(eq(payoutRow), eq("WALLET_UNAVAILABLE"), eq(twentyHoursLater), eq(true));
  }

  @Test
  void nonRetryableRejectionTerminalAndInvalidRefundReason() {
    Instant created = clock.instant();
    SettlementOutboxRow refundRow = row(OutboxOperation.REFUND, RefundReason.VOID, created);
    when(claim.claimDue(any(), any())).thenReturn(List.of(refundRow));
    when(refund.refund(any(), any(), any(), any(), any()))
        .thenReturn(new WalletCreditOutcome.Rejected(422, "REFUND_WINDOW_EXPIRED"));
    dispatcher.dispatchOnce();
    verify(finish).finishTerminal(refundRow, "REFUND_WINDOW_EXPIRED", clock.instant(), false);

    SettlementOutboxRow invalidReason = row(OutboxOperation.REFUND, null, created);
    when(claim.claimDue(any(), any())).thenReturn(List.of(invalidReason));
    dispatcher.dispatchOnce();
    verify(finish).finishTerminal(invalidReason, "INVALID_OUTBOX", clock.instant(), false);
    verify(refund, org.mockito.Mockito.times(1)).refund(any(), any(), any(), any(), any());
  }

  @Test
  void processExceptionIsContainedForLeaseExpiryRetry() {
    when(claim.claimDue(any(), any()))
        .thenReturn(List.of(row(OutboxOperation.PAYOUT, null, clock.instant())));
    when(payout.payout(any(), any(), any(), any())).thenThrow(new IllegalStateException("boom"));
    assertThat(dispatcher.dispatchOnce()).isZero();
  }

  @Test
  void scheduledDispatchIsNoOpWhenSchedulingDisabled() {
    SettlementDispatcher disabled =
        new SettlementDispatcher(claim, finish, payout, refund, props, clock, opsAlert, false);
    disabled.scheduledDispatch();
    verify(claim, never()).claimDue(any(), any());
  }

  @Test
  void retryDelayHelperAndScheduledInvocation() {
    assertThat(dispatcher.retryDelay(0, 7)).isEqualTo(Duration.ofSeconds(7));
    assertThat(dispatcher.retryDelay(0, null)).isEqualTo(Duration.ofSeconds(5));
    assertThat(dispatcher.retryDelay(2, 0)).isEqualTo(Duration.ofSeconds(20));
    assertThat(dispatcher.retryDelay(10, null)).isEqualTo(Duration.ofSeconds(30));
    when(claim.claimDue(any(), any())).thenReturn(List.of());
    dispatcher.scheduledDispatch();
    verify(claim).claimDue(any(), any());
  }
}
