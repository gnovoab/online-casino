package com.gnovoab.virtualsports.football.sportsbook.quarantine.replay;

import com.gnovoab.virtualsports.football.sportsbook.feed.FeedPoisonException;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedRecordContext;
import com.gnovoab.virtualsports.football.sportsbook.feed.SequenceGapException;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.FeedApplyService;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.FeedGapCoordinator;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.ReplayApplyResult;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineBufferRepository;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineBufferRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * In-process ops replay worker (no HTTP endpoint). Claims quarantined matches with replay_state
 * REQUESTED under a fenced lease, drains buffered rows in (partition, offset) order through the
 * same validation/apply pipeline (including the trigger row), records outcomes per row, and only
 * then unsuspends in a final matches FOR UPDATE transaction when zero unreplayed rows remain.
 * Sequence gaps during replay are routed to gap recovery (never classified as poison).
 */
@Component
@ConditionalOnProperty(
    name = "football.workers.enabled",
    havingValue = "true",
    matchIfMissing = true)
public class QuarantineReplayWorker {

  private static final Logger LOG = LoggerFactory.getLogger(QuarantineReplayWorker.class);

  private final ReplayClaimService claimService;
  private final ReplayRecoveryService recoveryService;
  private final FeedApplyService applyService;
  private final QuarantineBufferRepository buffer;
  private final FeedGapCoordinator gapCoordinator;
  private final OpsAlert opsAlert;
  private final Clock clock;
  private final String workerOwner = "replay-" + UUID.randomUUID();

  private final boolean schedulingEnabled;

  public QuarantineReplayWorker(
      ReplayClaimService claimService,
      ReplayRecoveryService recoveryService,
      FeedApplyService applyService,
      QuarantineBufferRepository buffer,
      FeedGapCoordinator gapCoordinator,
      OpsAlert opsAlert,
      Clock clock,
      @Value("${football.workers.scheduling-enabled:true}") boolean schedulingEnabled) {
    this.schedulingEnabled = schedulingEnabled;
    this.claimService = claimService;
    this.recoveryService = recoveryService;
    this.applyService = applyService;
    this.buffer = buffer;
    this.gapCoordinator = gapCoordinator;
    this.opsAlert = opsAlert;
    this.clock = clock;
  }

  @Scheduled(fixedDelayString = "${football.feed.replay-poll-interval-ms:2000}")
  public void scheduledReplay() {
    if (!schedulingEnabled) {
      return;
    }
    replayOnce();
  }

  /** Processes one claimed batch of replay requests; returns number of series handled. */
  public int replayOnce() {
    List<MatchRow> claimed = claimService.claim(workerOwner + ":" + UUID.randomUUID());
    int handled = 0;
    for (MatchRow match : claimed) {
      try {
        replaySeries(match);
      } catch (RuntimeException ex) {
        LOG.warn(
            "quarantine_replay_deferred seriesId={} error={}",
            match.seriesId(),
            ex.getClass().getSimpleName());
      }
      handled++;
    }
    return handled;
  }

  private void replaySeries(MatchRow match) {
    String seriesId = match.seriesId();
    UUID leaseToken = match.replayLeaseToken();
    if (leaseToken == null) {
      return;
    }
    while (true) {
      List<QuarantineBufferRow> rows = buffer.findUnappliedForSeriesOrdered(seriesId);
      if (rows.isEmpty()) {
        ClearOutcome outcome =
            recoveryService.tryClearQuarantine(seriesId, leaseToken, clock.instant());
        if (outcome == ClearOutcome.PENDING_NEW_ROWS) {
          continue;
        }
        return;
      }
      for (QuarantineBufferRow row : rows) {
        try {
          ReplayApplyResult result = applyService.applyReplay(row, seriesId, leaseToken);
          if (result == ReplayApplyResult.LEASE_LOST) {
            return;
          }
        } catch (FeedPoisonException poison) {
          recoveryService.markFailedAndReset(row.id(), seriesId, leaseToken, clock.instant());
          opsAlert.error("QUARANTINE_REPLAY_FAILED", seriesId);
          return;
        } catch (SequenceGapException gap) {
          gapCoordinator.recordGap(
              new FeedRecordContext(
                  row.topic(),
                  row.partition(),
                  row.kafkaOffset(),
                  row.seriesId(),
                  row.payload(),
                  row.headersJson(),
                  null,
                  null,
                  null),
              gap);
          recoveryService.pauseReplayForGap(seriesId, leaseToken, clock.instant());
          return;
        }
      }
    }
  }
}
