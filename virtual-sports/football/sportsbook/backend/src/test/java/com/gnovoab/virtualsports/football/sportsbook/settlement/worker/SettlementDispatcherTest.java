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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.TaskScheduler;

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
    assertThat(SettlementDispatcher.retryDelay(props, 0, 7)).isEqualTo(Duration.ofSeconds(7));
    assertThat(SettlementDispatcher.retryDelay(props, 0, 9999)).isEqualTo(Duration.ofSeconds(30));
    assertThat(SettlementDispatcher.retryDelay(props, 0, -1)).isEqualTo(Duration.ofSeconds(5));
    assertThat(SettlementDispatcher.retryDelay(props, 0, null)).isEqualTo(Duration.ofSeconds(5));
    assertThat(SettlementDispatcher.retryDelay(props, 2, 0)).isEqualTo(Duration.ofSeconds(20));
    assertThat(SettlementDispatcher.retryDelay(props, 10, null)).isEqualTo(Duration.ofSeconds(30));
    when(claim.claimDue(any(), any())).thenReturn(List.of());
    dispatcher.scheduledDispatch();
    verify(claim, org.mockito.Mockito.timeout(2000)).claimDue(any(), any());
    dispatcher.shutdown();
  }

  @Test
  void scheduledDispatchOffloadsHttpWorkAndIsolatesStalledPayoutFromOtherWorkers()
      throws Exception {
    SettlementOutboxRow payoutRow = row(OutboxOperation.PAYOUT, null, clock.instant());
    when(claim.claimDue(any(), any())).thenReturn(List.of(payoutRow));
    CountDownLatch payoutStarted = new CountDownLatch(1);
    CountDownLatch releasePayout = new CountDownLatch(1);
    when(payout.payout(any(), any(), any(), any()))
        .thenAnswer(invocation -> {
          payoutStarted.countDown();
          releasePayout.await(5, TimeUnit.SECONDS);
          return new WalletCreditOutcome.Retryable("WALLET_UNAVAILABLE", null);
        });
    dispatcher.scheduledDispatch();
    assertThat(payoutStarted.await(2, TimeUnit.SECONDS)).isTrue();
    // Scheduler/dispatch caller returned without waiting for payout HTTP/retry sleep.
    dispatcher.scheduledDispatch();
    verify(claim, org.mockito.Mockito.times(1))
        .claimDue(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    TaskScheduler scheduler =
        new com.gnovoab.virtualsports.football.sportsbook.config.SchedulingConfig().taskScheduler();
    CountDownLatch gapRecoveryRan = new CountDownLatch(1);
    scheduler.schedule(gapRecoveryRan::countDown, Instant.now());
    assertThat(gapRecoveryRan.await(2, TimeUnit.SECONDS)).isTrue();
    releasePayout.countDown();
    verify(finish, org.mockito.Mockito.timeout(2000))
        .finishRetryable(payoutRow, "WALLET_UNAVAILABLE", null, clock.instant());
    dispatcher.shutdown();
    if (scheduler
        instanceof org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler tpts) {
      tpts.shutdown();
    }
  }

  @Test
  void workerConcurrencyBoundsParallelPayouts() throws Exception {
    SettlementProperties limited =
        new SettlementProperties(
            20,
            2,
            Duration.ofSeconds(60),
            1000,
            Duration.ofSeconds(5),
            Duration.ofSeconds(30),
            Duration.ofHours(1),
            Duration.ofHours(20),
            List.of(Duration.ofSeconds(30)),
            Duration.ofSeconds(60),
            20);
    SettlementDispatcher bounded =
        new SettlementDispatcher(claim, finish, payout, refund, limited, clock, opsAlert, false);
    List<SettlementOutboxRow> rows =
        List.of(
            row(OutboxOperation.PAYOUT, null, clock.instant()),
            row(OutboxOperation.PAYOUT, null, clock.instant()),
            row(OutboxOperation.PAYOUT, null, clock.instant()),
            row(OutboxOperation.PAYOUT, null, clock.instant()));
    when(claim.claimDue(any(), any())).thenReturn(rows);
    CountDownLatch twoStarted = new CountDownLatch(2);
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger active = new AtomicInteger();
    AtomicInteger maxActive = new AtomicInteger();
    when(payout.payout(any(), any(), any(), any()))
        .thenAnswer(invocation -> {
          int nowActive = active.incrementAndGet();
          maxActive.accumulateAndGet(nowActive, Math::max);
          twoStarted.countDown();
          release.await(5, TimeUnit.SECONDS);
          active.decrementAndGet();
          return new WalletCreditOutcome.Succeeded(UUID.randomUUID(), BigDecimal.TEN);
        });
    java.util.concurrent.Future<Integer> future =
        java.util.concurrent.Executors.newSingleThreadExecutor()
            .submit(() -> bounded.dispatchOnce());
    assertThat(twoStarted.await(2, TimeUnit.SECONDS)).isTrue();
    Thread.sleep(100);
    release.countDown();
    assertThat(future.get(5, TimeUnit.SECONDS)).isEqualTo(4);
    assertThat(maxActive.get()).isLessThanOrEqualTo(2);
    bounded.shutdown();
  }
}
