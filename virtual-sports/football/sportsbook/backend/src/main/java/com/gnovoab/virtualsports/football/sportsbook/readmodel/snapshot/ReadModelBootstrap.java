package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Startup read-model bootstrap outside the Kafka poll path: fetches active match snapshots and
 * applies each atomically only when snapshot.lastSequenceNumber advances local state.
 */
@Component
public class ReadModelBootstrap {

  private static final Logger LOG = LoggerFactory.getLogger(ReadModelBootstrap.class);

  private final SnapshotRecoveryPort snapshotPort;
  private final SnapshotApplyService applyService;
  private final SnapshotRecoveryMetrics metrics;
  private final Clock clock;

  public ReadModelBootstrap(
      SnapshotRecoveryPort snapshotPort,
      SnapshotApplyService applyService,
      SnapshotRecoveryMetrics metrics,
      Clock clock) {
    this.snapshotPort = snapshotPort;
    this.applyService = applyService;
    this.metrics = metrics;
    this.clock = clock;
  }

  @EventListener(ApplicationReadyEvent.class)
  public void onApplicationReady() {
    try {
      bootstrapOnce();
    } catch (SnapshotRecoveryException ex) {
      metrics.recordFailure(ex.kind().name());
      LOG.error(
          "readmodel_bootstrap_failed kind={} status={} error={}",
          ex.kind(),
          ex.httpStatus(),
          ex.getClass().getSimpleName());
    } catch (RuntimeException ex) {
      metrics.recordFailure("DB_ERROR");
      LOG.error("readmodel_bootstrap_failed error={}", ex.getClass().getSimpleName());
    }
  }

  /** Fetches active snapshots outside any transaction and applies them monotonically. */
  public int bootstrapOnce() {
    List<MatchSnapshot> snapshots = snapshotPort.fetchActiveMatches();
    int applied = 0;
    for (MatchSnapshot snapshot : snapshots) {
      SnapshotApplyResult result = applyService.applySnapshot(snapshot, clock.instant());
      if (result.applied()) {
        applied++;
        metrics.recordApplied();
      }
    }
    return applied;
  }
}
