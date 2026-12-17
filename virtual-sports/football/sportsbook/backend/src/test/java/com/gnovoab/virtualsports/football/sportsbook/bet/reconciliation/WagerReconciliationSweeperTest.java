package com.gnovoab.virtualsports.football.sportsbook.bet.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetRow;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;
import com.gnovoab.virtualsports.football.sportsbook.config.SettlementProperties;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.LookupEntry;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.LookupOutcome;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletLookupPort;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class WagerReconciliationSweeperTest {

  private final ReconcileTransactionService tx = mock(ReconcileTransactionService.class);
  private final WalletLookupPort lookup = mock(WalletLookupPort.class);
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
  private final WagerReconciliationSweeper sweeper =
      new WagerReconciliationSweeper(tx, lookup, props, opsAlert, clock, true);
  private final UUID betId = UUID.randomUUID();
  private final UUID playerId = UUID.randomUUID();

  private BetRow row(Instant createdAt) {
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
        BetStatus.WAGER_UNKNOWN,
        null,
        null,
        null,
        null,
        null,
        createdAt.plusSeconds(600),
        null,
        null,
        null,
        createdAt.plusSeconds(30),
        0,
        null,
        null,
        null,
        createdAt,
        createdAt);
  }

  private LookupEntry entry(String type, String amount, String gameId, String ref) {
    return new LookupEntry(
        UUID.randomUUID(), type, new BigDecimal(amount), BigDecimal.TEN, gameId, ref);
  }

  @Test
  void scheduledSweepIsNoOpWhenSchedulingDisabled() {
    WagerReconciliationSweeper disabled =
        new WagerReconciliationSweeper(tx, lookup, props, opsAlert, clock, false);
    disabled.scheduledSweep();
    verify(tx, never()).claim(any(), any());
  }

  @Test
  void emptyBatchAndScheduledInvocation() {
    when(tx.claim(any(), any())).thenReturn(List.of());
    assertThat(sweeper.sweepOnce()).isZero();
    sweeper.scheduledSweep();
    verify(tx, org.mockito.Mockito.times(2)).claim(any(), any());
  }

  @Test
  void haltsAt20HoursBeforeLookup() {
    BetRow old = row(clock.instant().minus(Duration.ofHours(20)));
    when(tx.claim(any(), any())).thenReturn(List.of(old));
    when(tx.halt(old, clock.instant())).thenReturn(true);
    sweeper.sweepOnce();
    verify(lookup, never()).lookupWager(any(), any(), any());
    verify(tx).halt(old, clock.instant());
    verify(opsAlert).error("WAGER_RECONCILIATION_HALT_20H", betId.toString());
  }

  @Test
  void warnsAtOneHourAndResolvesVerifiedFoundEntry() {
    BetRow oneHourOld = row(clock.instant().minus(Duration.ofHours(1)));
    when(tx.claim(any(), any())).thenReturn(List.of(oneHourOld));
    when(lookup.lookupWager(eq(playerId), eq(betId), any()))
        .thenReturn(
            new LookupOutcome.Found(entry("WAGER", "2.50", "virtual-football", betId.toString())));
    sweeper.sweepOnce();
    verify(opsAlert).warn("WAGER_RECONCILIATION_AGE_WARN", betId.toString());
    verify(tx)
        .resolveConfirmed(
            eq(oneHourOld),
            any(LookupEntry.class),
            eq(WalletCallContext.empty()),
            eq(clock.instant()));
  }

  @Test
  void mismatchedFoundEntryReschedulesWithWarning() {
    BetRow fresh = row(clock.instant());
    when(tx.claim(any(), any())).thenReturn(List.of(fresh));
    for (LookupEntry bad :
        List.of(
            entry("PAYOUT", "2.50", "virtual-football", betId.toString()),
            entry("WAGER", "9.99", "virtual-football", betId.toString()),
            entry("WAGER", "2.50", "other-game", betId.toString()),
            entry("WAGER", "2.50", "virtual-football", UUID.randomUUID().toString()))) {
      when(lookup.lookupWager(eq(playerId), eq(betId), any()))
          .thenReturn(new LookupOutcome.Found(bad));
      sweeper.sweepOnce();
    }
    verify(tx, org.mockito.Mockito.times(4)).reschedule(fresh, clock.instant(), "LOOKUP_MISMATCH");
    verify(opsAlert, org.mockito.Mockito.times(4)).warn("WAGER_LOOKUP_MISMATCH", betId.toString());
  }

  @Test
  void notFoundRetryableRejectedAndRuntimeOutcomes() {
    BetRow fresh = row(clock.instant());
    when(tx.claim(any(), any())).thenReturn(List.of(fresh));
    when(lookup.lookupWager(eq(playerId), eq(betId), any()))
        .thenReturn(new LookupOutcome.NotFound());
    sweeper.sweepOnce();
    verify(tx).resolveNotFound(fresh, clock.instant());

    when(lookup.lookupWager(eq(playerId), eq(betId), any()))
        .thenReturn(new LookupOutcome.Retryable("WALLET_UNAVAILABLE", null));
    sweeper.sweepOnce();
    verify(tx).reschedule(fresh, clock.instant(), "WALLET_UNAVAILABLE");

    when(lookup.lookupWager(eq(playerId), eq(betId), any()))
        .thenReturn(new LookupOutcome.Retryable(null, null));
    sweeper.sweepOnce();
    verify(tx, org.mockito.Mockito.times(2))
        .reschedule(fresh, clock.instant(), "WALLET_UNAVAILABLE");

    when(lookup.lookupWager(eq(playerId), eq(betId), any()))
        .thenReturn(new LookupOutcome.Rejected(403, "GAME_ACCESS_DENIED"));
    sweeper.sweepOnce();
    verify(tx).reschedule(fresh, clock.instant(), "GAME_ACCESS_DENIED");
    verify(opsAlert).warn("WAGER_LOOKUP_REJECTED", betId.toString());

    when(lookup.lookupWager(eq(playerId), eq(betId), any()))
        .thenThrow(new IllegalStateException("network"));
    sweeper.sweepOnce();
    verify(tx, org.mockito.Mockito.times(3))
        .reschedule(fresh, clock.instant(), "WALLET_UNAVAILABLE");
  }

  @Test
  void crossing20HoursDuringLookupHaltsInsteadOfRescheduling() {
    BetRow almostOld = row(clock.instant().minus(Duration.ofHours(19)));
    when(tx.claim(any(), any())).thenReturn(List.of(almostOld));
    Instant afterTwenty = clock.instant().plus(Duration.ofHours(2));
    when(lookup.lookupWager(eq(playerId), eq(betId), any()))
        .thenAnswer(invocation -> {
          clock.set(afterTwenty);
          return new LookupOutcome.Retryable("WALLET_UNAVAILABLE", null);
        });
    sweeper.sweepOnce();
    verify(tx).halt(almostOld, afterTwenty);
    verify(tx, never()).reschedule(any(), any(), any());
  }

  @Test
  void unexpectedErrorIsContained() {
    BetRow fresh = row(clock.instant());
    when(tx.claim(any(), any())).thenReturn(List.of(fresh));
    when(lookup.lookupWager(eq(playerId), eq(betId), any()))
        .thenReturn(new LookupOutcome.NotFound());
    when(tx.resolveNotFound(any(), any())).thenThrow(new IllegalStateException("db"));
    assertThat(sweeper.sweepOnce()).isZero();
  }
}
