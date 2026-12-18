package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

import com.gnovoab.virtualsports.football.sportsbook.feed.FeedMetrics;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.MatchSnapshot;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.SnapshotApplyResult;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.SnapshotApplyService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.SnapshotRecoveryException;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.SnapshotRecoveryMetrics;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.SnapshotRecoveryPort;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Separate sequence-gap recovery worker: fetches GET /v1/matches/{seriesId}/snapshot outside the
 * Kafka poll path and DB transactions, applies the snapshot atomically only when it closes the
 * recorded gap, and resumes the paused partition. Gap failures retry with bounded jittered backoff
 * and never classify the gap as poison or skip the offset.
 */
@Component
@ConditionalOnProperty(
    name = "football.workers.enabled",
    havingValue = "true",
    matchIfMissing = true)
public class SequenceGapRecoveryWorker {

  private static final Logger LOG = LoggerFactory.getLogger(SequenceGapRecoveryWorker.class);
  static final long BASE_BACKOFF_MS = 1000L;
  static final long MAX_BACKOFF_MS = 30_000L;

  private final FeedGapCoordinator coordinator;
  private final SnapshotRecoveryPort snapshotPort;
  private final SnapshotApplyService applyService;
  private final FeedPartitionController partitions;
  private final FeedMetrics feedMetrics;
  private final SnapshotRecoveryMetrics snapshotMetrics;
  private final OpsAlert opsAlert;
  private final Clock clock;
  private final boolean schedulingEnabled;

  public SequenceGapRecoveryWorker(
      FeedGapCoordinator coordinator,
      SnapshotRecoveryPort snapshotPort,
      SnapshotApplyService applyService,
      FeedPartitionController partitions,
      FeedMetrics feedMetrics,
      SnapshotRecoveryMetrics snapshotMetrics,
      OpsAlert opsAlert,
      Clock clock,
      @Value("${football.workers.scheduling-enabled:true}") boolean schedulingEnabled) {
    this.coordinator = coordinator;
    this.snapshotPort = snapshotPort;
    this.applyService = applyService;
    this.partitions = partitions;
    this.feedMetrics = feedMetrics;
    this.snapshotMetrics = snapshotMetrics;
    this.opsAlert = opsAlert;
    this.clock = clock;
    this.schedulingEnabled = schedulingEnabled;
  }

  @Scheduled(fixedDelayString = "${football.feed.snapshot-recovery-poll-interval-ms:1000}")
  public void scheduledRecovery() {
    if (!schedulingEnabled) {
      return;
    }
    recoveryTick();
  }

  /** Attempts due gaps once; returns number of gaps recovered and resumed. */
  public int recoveryTick() {
    Instant now = clock.instant();
    int recovered = 0;
    for (FeedGapCoordinator.PendingGap gap : coordinator.dueGaps(now)) {
      if (recoverGap(gap)) {
        recovered++;
      }
    }
    return recovered;
  }

  private boolean recoverGap(FeedGapCoordinator.PendingGap gap) {
    try {
      Optional<MatchSnapshot> snapshotOpt = snapshotPort.fetchSnapshot(gap.seriesId());
      if (snapshotOpt.isEmpty()) {
        snapshotMetrics.recordFailure("MISSING");
        opsAlert.error("SEQUENCE_GAP_SNAPSHOT_MISSING", gap.seriesId());
        reschedule(gap);
        return false;
      }
      MatchSnapshot snapshot = snapshotOpt.get();
      if (!snapshot.seriesId().equals(gap.seriesId())) {
        snapshotMetrics.recordFailure("SERIES_MISMATCH");
        opsAlert.error("SEQUENCE_GAP_SNAPSHOT_MISMATCH", gap.seriesId());
        reschedule(gap);
        return false;
      }
      SnapshotApplyResult result =
          applyService.applySnapshot(
              snapshot,
              new com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext(
                  gap.correlationId(), gap.traceParent(), gap.traceState()),
              clock.instant());
      if (result.lastAppliedSequence() >= gap.actualSequence()) {
        coordinator.complete(gap.seriesId(), gap.actualSequence());
        if (!coordinator.hasPendingForPartition(gap.topic(), gap.partition())) {
          partitions.resume(gap.topic(), gap.partition());
          feedMetrics.recordPartitionResume(FeedMetrics.PAUSE_SEQUENCE_GAP);
        }
        feedMetrics.recordGapRecovered();
        if (result.applied()) {
          snapshotMetrics.recordApplied();
        }
        return true;
      }
      snapshotMetrics.recordFailure("NOT_CLOSING");
      opsAlert.error("SEQUENCE_GAP_NOT_CLOSED", gap.seriesId());
      reschedule(gap);
      return false;
    } catch (SnapshotRecoveryException ex) {
      snapshotMetrics.recordFailure(ex.kind().name());
      opsAlert.error("SEQUENCE_GAP_SNAPSHOT_ERROR", gap.seriesId());
      reschedule(gap);
      return false;
    } catch (RuntimeException ex) {
      snapshotMetrics.recordFailure("DB_ERROR");
      opsAlert.error("SEQUENCE_GAP_APPLY_ERROR", gap.seriesId());
      LOG.warn(
          "sequence_gap_apply_failed seriesId={} error={}",
          gap.seriesId(),
          ex.getClass().getSimpleName());
      reschedule(gap);
      return false;
    }
  }

  private void reschedule(FeedGapCoordinator.PendingGap gap) {
    int attempts = gap.attempts() + 1;
    Instant now = clock.instant();
    coordinator.reschedule(
        gap.seriesId(), gap.actualSequence(), attempts, now.plus(backoff(attempts)));
  }

  static Duration backoff(int attempts) {
    long exponential = BASE_BACKOFF_MS;
    for (int i = 1; i < attempts && exponential < MAX_BACKOFF_MS; i++) {
      exponential = Math.min(MAX_BACKOFF_MS, exponential * 2);
    }
    long maxJitter = exponential / 4;
    long jitter = Math.floorMod(UUID.randomUUID().getLeastSignificantBits(), maxJitter + 1);
    return Duration.ofMillis(exponential - jitter);
  }
}
