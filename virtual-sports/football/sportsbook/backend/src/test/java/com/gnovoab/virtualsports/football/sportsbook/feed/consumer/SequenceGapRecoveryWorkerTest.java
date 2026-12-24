package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.feed.FeedMetrics;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedRecordContext;
import com.gnovoab.virtualsports.football.sportsbook.feed.SequenceGapException;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.MatchSnapshot;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.SnapshotApplyResult;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.SnapshotApplyService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.SnapshotRecoveryException;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.SnapshotRecoveryMetrics;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.SnapshotRecoveryPort;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class SequenceGapRecoveryWorkerTest {

  private final List<String> paused = new ArrayList<>();
  private final List<String> resumed = new ArrayList<>();
  private final FeedPartitionController partitions =
      new FeedPartitionController() {
        @Override
        public void pause(String topic, int partition) {
          paused.add(topic + ":" + partition);
        }

        @Override
        public void resume(String topic, int partition) {
          resumed.add(topic + ":" + partition);
        }
      };
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final FeedMetrics feedMetrics = new FeedMetrics(registry);
  private final SnapshotRecoveryMetrics snapshotMetrics = new SnapshotRecoveryMetrics(registry);
  private final SnapshotRecoveryPort snapshotPort = mock(SnapshotRecoveryPort.class);
  private final SnapshotApplyService applyService = mock(SnapshotApplyService.class);
  private final OpsAlert opsAlert = mock(OpsAlert.class);
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
  private final FeedGapCoordinator coordinator =
      new FeedGapCoordinator(partitions, feedMetrics, clock);
  private final SequenceGapRecoveryWorker worker =
      new SequenceGapRecoveryWorker(
          coordinator,
          snapshotPort,
          applyService,
          partitions,
          feedMetrics,
          snapshotMetrics,
          opsAlert,
          clock,
          true);

  @BeforeEach
  void recordGap() {
    coordinator.recordGap(context("vf-1", 2, 42), new SequenceGapException("vf-1", 3, 4));
  }

  private FeedRecordContext context(String seriesId, int partition, long offset) {
    return new FeedRecordContext(
        "vs.soccer.match-events.v1",
        partition,
        offset,
        seriesId,
        "{}".getBytes(StandardCharsets.UTF_8),
        "{}",
        null,
        null,
        null);
  }

  private MatchSnapshot snapshot(String seriesId, long sequence) {
    return new MatchSnapshot(
        seriesId,
        "league",
        "League",
        "Home",
        "Away",
        clock.instant().plusSeconds(3600),
        sequence,
        List.of(
            new MatchSnapshot.MarketSnapshot(
                "1X2",
                "Match Result",
                SelectionStatus.OPEN,
                List.of(
                    new MatchSnapshot.SelectionSnapshot(
                        "HOME",
                        SelectionStatus.OPEN,
                        new BigDecimal("2.10"),
                        1,
                        clock.instant().plusSeconds(300),
                        null)))));
  }

  @Test
  void closingSnapshotResumesPartitionAndClearsGap() {
    when(snapshotPort.fetchSnapshot("vf-1")).thenReturn(Optional.of(snapshot("vf-1", 5)));
    when(applyService.applySnapshot(any(), any(), any()))
        .thenReturn(new SnapshotApplyResult(true, 5, false));
    assertThat(worker.recoveryTick()).isEqualTo(1);
    assertThat(coordinator.pendingCount()).isZero();
    assertThat(resumed).containsExactly("vs.soccer.match-events.v1:2");
    assertThat(registry.get("vs.feed.sequence.gap.recovered").counter().count()).isEqualTo(1.0);
    assertThat(registry.get("vs.feed.snapshot.applied").counter().count()).isEqualTo(1.0);
  }

  @Test
  void missingOrNonClosingSnapshotKeepsPartitionPausedAndRetriesWithBackoff() {
    when(snapshotPort.fetchSnapshot("vf-1")).thenReturn(Optional.empty());
    assertThat(worker.recoveryTick()).isZero();
    verify(opsAlert).error("SEQUENCE_GAP_SNAPSHOT_MISSING", "vf-1");
    assertThat(coordinator.find("vf-1").orElseThrow().attempts()).isEqualTo(1);
    assertThat(resumed).isEmpty();
    assertThat(
            registry.get("vs.feed.snapshot.failures").tag("outcome", "MISSING").counter().count())
        .isEqualTo(1.0);
    // Not due until bounded backoff elapses.
    assertThat(worker.recoveryTick()).isZero();
    assertThat(coordinator.find("vf-1").orElseThrow().attempts()).isEqualTo(1);
    clock.advance(Duration.ofSeconds(2));
    when(snapshotPort.fetchSnapshot("vf-1")).thenReturn(Optional.of(snapshot("vf-1", 5)));
    when(applyService.applySnapshot(any(), any(), any()))
        .thenReturn(new SnapshotApplyResult(false, 3, false));
    assertThat(worker.recoveryTick()).isZero();
    verify(opsAlert).error("SEQUENCE_GAP_NOT_CLOSED", "vf-1");
    assertThat(coordinator.find("vf-1").orElseThrow().attempts()).isEqualTo(2);
  }

  @Test
  void snapshotErrorsAndApplyErrorsAreEscalatedAndRetriedWithoutResume() {
    when(snapshotPort.fetchSnapshot("vf-1"))
        .thenThrow(
            new SnapshotRecoveryException(SnapshotRecoveryException.Kind.UNAVAILABLE, 503, "x"));
    assertThat(worker.recoveryTick()).isZero();
    verify(opsAlert).error("SEQUENCE_GAP_SNAPSHOT_ERROR", "vf-1");
    assertThat(resumed).isEmpty();
    clock.advance(Duration.ofSeconds(2));
    doReturn(Optional.of(snapshot("vf-1", 5))).when(snapshotPort).fetchSnapshot("vf-1");
    when(applyService.applySnapshot(any(), any(), any()))
        .thenThrow(new IllegalStateException("db"));
    assertThat(worker.recoveryTick()).isZero();
    verify(opsAlert).error("SEQUENCE_GAP_APPLY_ERROR", "vf-1");
    assertThat(coordinator.find("vf-1").orElseThrow().attempts()).isEqualTo(2);
  }

  @Test
  void quarantinedMatchDoesNotCloseGapAndDoesNotResume() {
    when(snapshotPort.fetchSnapshot("vf-1")).thenReturn(Optional.of(snapshot("vf-1", 5)));
    when(applyService.applySnapshot(any(), any(), any()))
        .thenReturn(new SnapshotApplyResult(false, 2, true));
    assertThat(worker.recoveryTick()).isZero();
    verify(opsAlert).error("SEQUENCE_GAP_NOT_CLOSED", "vf-1");
    assertThat(resumed).isEmpty();
  }

  @Test
  void partitionResumesOnlyWhenAllPendingGapsOnItClose() {
    coordinator.recordGap(context("vf-2", 2, 43), new SequenceGapException("vf-2", 3, 4));
    when(snapshotPort.fetchSnapshot("vf-1")).thenReturn(Optional.of(snapshot("vf-1", 5)));
    when(snapshotPort.fetchSnapshot("vf-2")).thenReturn(Optional.empty());
    when(applyService.applySnapshot(any(), any(), any()))
        .thenReturn(new SnapshotApplyResult(true, 5, false));
    assertThat(worker.recoveryTick()).isEqualTo(1);
    assertThat(resumed).isEmpty();
    assertThat(coordinator.pendingCount()).isEqualTo(1);
    clock.advance(Duration.ofSeconds(2));
    when(snapshotPort.fetchSnapshot("vf-2")).thenReturn(Optional.of(snapshot("vf-2", 5)));
    assertThat(worker.recoveryTick()).isEqualTo(1);
    assertThat(resumed).containsExactly("vs.soccer.match-events.v1:2");
  }

  @Test
  void backoffIsBoundedJitteredAndScheduledRecoveryHonorsToggle() {
    for (int i = 0; i < 20; i++) {
      assertThat(SequenceGapRecoveryWorker.backoff(1))
          .isBetween(Duration.ofMillis(750), Duration.ofMillis(1000));
      assertThat(SequenceGapRecoveryWorker.backoff(2))
          .isBetween(Duration.ofMillis(1500), Duration.ofMillis(2000));
      assertThat(SequenceGapRecoveryWorker.backoff(10))
          .isBetween(Duration.ofMillis(22500), Duration.ofMillis(30000));
    }
    SequenceGapRecoveryWorker disabled =
        new SequenceGapRecoveryWorker(
            coordinator,
            snapshotPort,
            applyService,
            partitions,
            feedMetrics,
            snapshotMetrics,
            opsAlert,
            clock,
            false);
    disabled.scheduledRecovery();
    verify(snapshotPort, never()).fetchSnapshot(any());
  }

  @Test
  @DisplayName(
      "exact actual gap sequence closes the gap and resumes without counting an unapplied"
          + " snapshot")
  void exactActualSequenceClosesGapAndResumesWithoutCountingUnappliedSnapshot() {
    when(snapshotPort.fetchSnapshot("vf-1")).thenReturn(Optional.of(snapshot("vf-1", 4)));
    when(applyService.applySnapshot(any(), any(), any()))
        .thenReturn(new SnapshotApplyResult(false, 4, false));
    assertThat(worker.recoveryTick()).isEqualTo(1);
    assertThat(coordinator.pendingCount()).isZero();
    assertThat(resumed).containsExactly("vs.soccer.match-events.v1:2");
    assertThat(registry.get("vs.feed.sequence.gap.recovered").counter().count()).isEqualTo(1.0);
    assertThat(
            registry.getMeters().stream()
                .filter(meter -> meter.getId().getName().equals("vs.feed.snapshot.applied"))
                .count())
        .isZero();
  }

  @Test
  @DisplayName("applied non-closing snapshot never resumes or skips the gap offset")
  void appliedNonClosingSnapshotNeverResumesOrSkipsGapOffset() {
    when(snapshotPort.fetchSnapshot("vf-1")).thenReturn(Optional.of(snapshot("vf-1", 3)));
    when(applyService.applySnapshot(any(), any(), any()))
        .thenReturn(new SnapshotApplyResult(true, 3, false));
    assertThat(worker.recoveryTick()).isZero();
    verify(opsAlert).error("SEQUENCE_GAP_NOT_CLOSED", "vf-1");
    assertThat(coordinator.pendingCount()).isEqualTo(1);
    assertThat(coordinator.find("vf-1").orElseThrow().offset()).isEqualTo(42L);
    assertThat(resumed).isEmpty();
    assertThat(coordinator.find("vf-1").orElseThrow().attempts()).isEqualTo(1);
    assertThat(
            registry.getMeters().stream()
                .filter(meter -> meter.getId().getName().equals("vs.feed.snapshot.applied"))
                .count())
        .isZero();
    clock.advance(Duration.ofSeconds(2));
    when(snapshotPort.fetchSnapshot("vf-1")).thenReturn(Optional.of(snapshot("vf-1", 4)));
    when(applyService.applySnapshot(any(), any(), any()))
        .thenReturn(new SnapshotApplyResult(true, 4, false));
    assertThat(worker.recoveryTick()).isEqualTo(1);
    assertThat(resumed).containsExactly("vs.soccer.match-events.v1:2");
  }

  @Test
  void mismatchedSnapshotSeriesIsRejectedWithoutApplying() {
    when(snapshotPort.fetchSnapshot("vf-1")).thenReturn(Optional.of(snapshot("vf-other", 5)));
    assertThat(worker.recoveryTick()).isZero();
    verify(opsAlert).error("SEQUENCE_GAP_SNAPSHOT_MISMATCH", "vf-1");
    verify(applyService, never()).applySnapshot(any(), any(), any());
    assertThat(resumed).isEmpty();
    assertThat(coordinator.find("vf-1").orElseThrow().attempts()).isEqualTo(1);
  }
}
