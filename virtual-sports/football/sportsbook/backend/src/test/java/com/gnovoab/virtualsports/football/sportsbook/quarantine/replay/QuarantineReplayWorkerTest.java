package com.gnovoab.virtualsports.football.sportsbook.quarantine.replay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.feed.DlqErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedPoisonException;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedRecordContext;
import com.gnovoab.virtualsports.football.sportsbook.feed.SequenceGapException;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.FeedApplyService;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.FeedGapCoordinator;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.ReplayApplyResult;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineBufferRepository;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineBufferRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.ReplayState;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class QuarantineReplayWorkerTest {

  private final ReplayClaimService claim = mock(ReplayClaimService.class);
  private final ReplayRecoveryService recovery = mock(ReplayRecoveryService.class);
  private final FeedApplyService apply = mock(FeedApplyService.class);
  private final QuarantineBufferRepository buffer = mock(QuarantineBufferRepository.class);
  private final FeedGapCoordinator gapCoordinator = mock(FeedGapCoordinator.class);
  private final OpsAlert opsAlert = mock(OpsAlert.class);
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
  private final QuarantineReplayWorker worker =
      new QuarantineReplayWorker(
          claim, recovery, apply, buffer, gapCoordinator, opsAlert, clock, true);
  private final UUID leaseToken = UUID.randomUUID();

  private MatchRow match(UUID token) {
    return new MatchRow(
        "vf-1",
        "league",
        "League",
        "Home",
        "Away",
        clock.instant(),
        1,
        true,
        "INVALID_JSON",
        clock.instant(),
        ReplayState.IN_PROGRESS,
        clock.instant(),
        "owner",
        token,
        clock.instant().plusSeconds(60),
        clock.instant(),
        clock.instant());
  }

  private QuarantineBufferRow row(long id) {
    return new QuarantineBufferRow(
        id,
        "vs.soccer.match-events.v1",
        0,
        1L,
        "vf-1",
        null,
        1L,
        1,
        new byte[0],
        "{}",
        "INVALID_JSON",
        true,
        null,
        clock.instant(),
        null,
        null,
        null);
  }

  @Test
  void drainsBufferedRowsInOrderThenClearsQuarantine() {
    QuarantineBufferRow first = row(1);
    QuarantineBufferRow second = row(2);
    when(claim.claim(any())).thenReturn(List.of(match(leaseToken)));
    when(buffer.findUnappliedForSeriesOrdered("vf-1"))
        .thenReturn(List.of(first, second))
        .thenReturn(List.of());
    when(apply.applyReplay(first, "vf-1", leaseToken)).thenReturn(ReplayApplyResult.APPLIED);
    when(apply.applyReplay(second, "vf-1", leaseToken)).thenReturn(ReplayApplyResult.FENCED);
    when(recovery.tryClearQuarantine("vf-1", leaseToken, clock.instant()))
        .thenReturn(ClearOutcome.CLEARED);
    assertThat(worker.replayOnce()).isEqualTo(1);
    verify(apply).applyReplay(first, "vf-1", leaseToken);
    verify(apply).applyReplay(second, "vf-1", leaseToken);
    verify(recovery).tryClearQuarantine("vf-1", leaseToken, clock.instant());
    assertThat(worker.replayOnce()).isEqualTo(1);
  }

  @Test
  void newRowsArrivingDuringFinalClearKeepDraining() {
    when(claim.claim(any())).thenReturn(List.of(match(leaseToken)));
    when(buffer.findUnappliedForSeriesOrdered("vf-1")).thenReturn(List.of());
    when(recovery.tryClearQuarantine("vf-1", leaseToken, clock.instant()))
        .thenReturn(ClearOutcome.PENDING_NEW_ROWS, ClearOutcome.CLEARED);
    assertThat(worker.replayOnce()).isEqualTo(1);
    verify(buffer, org.mockito.Mockito.times(2)).findUnappliedForSeriesOrdered("vf-1");
  }

  @Test
  void leaseLostStopsWithoutFailureReset() {
    when(claim.claim(any())).thenReturn(List.of(match(leaseToken)));
    when(buffer.findUnappliedForSeriesOrdered("vf-1")).thenReturn(List.of(row(1)));
    when(apply.applyReplay(any(), any(), any())).thenReturn(ReplayApplyResult.LEASE_LOST);
    worker.replayOnce();
    verify(recovery, never()).markFailedAndReset(any(Long.class), any(), any(), any());
    verify(opsAlert, never()).error(any(), any());
  }

  @Test
  void deterministicFailureStopsKeepsQuarantinedAndAlerts() {
    when(claim.claim(any())).thenReturn(List.of(match(leaseToken)));
    when(buffer.findUnappliedForSeriesOrdered("vf-1")).thenReturn(List.of(row(1), row(2)));
    when(apply.applyReplay(any(), any(), any()))
        .thenThrow(new FeedPoisonException(DlqErrorCode.UNKNOWN_SELECTION, null, null, null));
    worker.replayOnce();
    verify(recovery).markFailedAndReset(1L, "vf-1", leaseToken, clock.instant());
    verify(opsAlert).error("QUARANTINE_REPLAY_FAILED", "vf-1");
    verify(apply, org.mockito.Mockito.times(1)).applyReplay(any(), any(), any());
  }

  @Test
  void unexpectedErrorIsDeferredAndMissingTokenIgnored() {
    when(claim.claim(any())).thenReturn(List.of(match(null), match(leaseToken)));
    when(buffer.findUnappliedForSeriesOrdered("vf-1")).thenReturn(List.of(row(1)));
    when(apply.applyReplay(any(), any(), any())).thenThrow(new IllegalStateException("db"));
    assertThat(worker.replayOnce()).isEqualTo(2);
    verify(recovery, never()).tryClearQuarantine(any(), any(), any());
  }

  @Test
  void scheduledReplayIsNoOpWhenSchedulingDisabled() {
    QuarantineReplayWorker disabled =
        new QuarantineReplayWorker(
            claim, recovery, apply, buffer, gapCoordinator, opsAlert, clock, false);
    disabled.scheduledReplay();
    verify(claim, never()).claim(any());
  }

  @Test
  void scheduledInvocationRunsReplay() {
    when(claim.claim(any())).thenReturn(List.of());
    worker.scheduledReplay();
    verify(claim).claim(any());
  }

  @Test
  void replaySequenceGapIsRoutedToGapRecoveryNotPoisonFailure() {
    when(claim.claim(any())).thenReturn(List.of(match(leaseToken)));
    when(buffer.findUnappliedForSeriesOrdered("vf-1")).thenReturn(List.of(row(1)));
    SequenceGapException gap = new SequenceGapException("vf-1", 2, 4);
    when(apply.applyReplay(any(), any(), any())).thenThrow(gap);
    worker.replayOnce();
    verify(gapCoordinator)
        .recordGap(any(FeedRecordContext.class), org.mockito.ArgumentMatchers.eq(gap));
    verify(recovery).pauseReplayForGap("vf-1", leaseToken, clock.instant());
    verify(recovery, never()).markFailedAndReset(any(Long.class), any(), any(), any());
    verify(opsAlert, never()).error("QUARANTINE_REPLAY_FAILED", "vf-1");
  }
}
