package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Startup read-model bootstrap outside the Kafka poll path: fetches active match snapshots and
 * applies each atomically only when snapshot.lastSequenceNumber advances local state. Failures are
 * retried with bounded exponential backoff (injected Clock/Sleeper), emitting bounded metrics/logs
 * and never applying partial local state on failure.
 */
@Component
public class ReadModelBootstrap implements SmartLifecycle {

  private static final Logger LOG = LoggerFactory.getLogger(ReadModelBootstrap.class);
  static final int MAX_ATTEMPTS = 5;
  static final Duration BASE_BACKOFF = Duration.ofMillis(200);
  static final Duration MAX_BACKOFF = Duration.ofSeconds(2);
  private static final int LIFECYCLE_PHASE = Integer.MIN_VALUE + 1000;

  private final SnapshotRecoveryPort snapshotPort;
  private final SnapshotApplyService applyService;
  private final SnapshotRecoveryMetrics metrics;
  private final Clock clock;
  private final ReadModelBootstrapSleeper sleeper;
  private volatile boolean running;

  public ReadModelBootstrap(
      SnapshotRecoveryPort snapshotPort,
      SnapshotApplyService applyService,
      SnapshotRecoveryMetrics metrics,
      Clock clock,
      ReadModelBootstrapSleeper sleeper) {
    this.snapshotPort = snapshotPort;
    this.applyService = applyService;
    this.metrics = metrics;
    this.clock = clock;
    this.sleeper = sleeper;
  }

  /**
   * Runs in the earliest lifecycle phase, before Kafka listener containers start, so bootstrap
   * completes (or fails closed after bounded retries) before feed consumption begins.
   */
  @Override
  public void start() {
    bootstrapWithRetry();
    running = true;
  }

  @Override
  public void stop() {
    running = false;
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  @Override
  public int getPhase() {
    return LIFECYCLE_PHASE;
  }

  /** Bounded startup retry/backoff; returns applied count (0 when all attempts fail closed). */
  public int bootstrapWithRetry() {
    SnapshotRecoveryException lastRecovery = null;
    RuntimeException lastRuntime = null;
    for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
      try {
        int applied = bootstrapOnce();
        if (attempt > 1) {
          LOG.info("readmodel_bootstrap_recovered attempts={} applied={}", attempt, applied);
        }
        return applied;
      } catch (SnapshotRecoveryException ex) {
        lastRecovery = ex;
        lastRuntime = null;
        metrics.recordFailure(ex.kind().name());
        LOG.warn(
            "readmodel_bootstrap_attempt_failed attempt={} maxAttempts={} kind={} status={} error={}",
            attempt,
            MAX_ATTEMPTS,
            ex.kind(),
            ex.httpStatus(),
            ex.getClass().getSimpleName());
      } catch (RuntimeException ex) {
        lastRuntime = ex;
        lastRecovery = null;
        metrics.recordFailure("DB_ERROR");
        LOG.warn(
            "readmodel_bootstrap_attempt_failed attempt={} maxAttempts={} error={}",
            attempt,
            MAX_ATTEMPTS,
            ex.getClass().getSimpleName());
      }
      if (attempt < MAX_ATTEMPTS) {
        sleeper.sleep(backoffForAttempt(attempt));
      }
    }
    if (lastRecovery != null) {
      LOG.error(
          "readmodel_bootstrap_failed attempts={} kind={} status={}",
          MAX_ATTEMPTS,
          lastRecovery.kind(),
          lastRecovery.httpStatus());
    } else {
      LOG.error(
          "readmodel_bootstrap_failed attempts={} error={}",
          MAX_ATTEMPTS,
          lastRuntime == null ? "UNKNOWN" : lastRuntime.getClass().getSimpleName());
    }
    return 0;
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

  static Duration backoffForAttempt(int attempt) {
    Duration delay = BASE_BACKOFF.multipliedBy(1L << Math.min(Math.max(0, attempt - 1), 10));
    return delay.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : delay;
  }
}
