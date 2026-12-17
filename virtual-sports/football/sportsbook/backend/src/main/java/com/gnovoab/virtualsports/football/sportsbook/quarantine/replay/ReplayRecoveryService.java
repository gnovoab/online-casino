package com.gnovoab.virtualsports.football.sportsbook.quarantine.replay;

import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineBufferRepository;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.ReplayState;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Guarded replay failure reset and final fenced unsuspend transactions (no HTTP). */
@Service
public class ReplayRecoveryService {

  private final MatchReadModelService readModel;
  private final QuarantineBufferRepository buffer;
  private final QuarantineService quarantineService;

  public ReplayRecoveryService(
      MatchReadModelService readModel,
      QuarantineBufferRepository buffer,
      QuarantineService quarantineService) {
    this.readModel = readModel;
    this.buffer = buffer;
    this.quarantineService = quarantineService;
  }

  /** Stops replay on deterministic failure: row FAILED, stays quarantined, resets replay state. */
  @Transactional
  public boolean markFailedAndReset(long rowId, String seriesId, UUID leaseToken, Instant now) {
    Optional<MatchRow> locked = readModel.lockMatchForUpdate(seriesId);
    if (locked.isEmpty()
        || !locked.get().quarantined()
        || locked.get().replayState() != ReplayState.IN_PROGRESS
        || locked.get().replayLeaseToken() == null
        || !locked.get().replayLeaseToken().equals(leaseToken)) {
      return false;
    }
    quarantineService.markRowReplayFailed(rowId, now);
    readModel.resetReplayToNoneForLease(seriesId, leaseToken, now);
    quarantineService.clearDlqPublishedForSeriesTriggers(seriesId);
    return true;
  }

  /** Final matches FOR UPDATE transaction: unsuspends only when zero unreplayed rows remain. */
  @Transactional
  public ClearOutcome tryClearQuarantine(String seriesId, UUID leaseToken, Instant now) {
    Optional<MatchRow> locked = readModel.lockMatchForUpdate(seriesId);
    if (locked.isEmpty()
        || !locked.get().quarantined()
        || locked.get().replayState() != ReplayState.IN_PROGRESS
        || locked.get().replayLeaseToken() == null
        || !locked.get().replayLeaseToken().equals(leaseToken)) {
      return ClearOutcome.LEASE_LOST;
    }
    if (buffer.countUnappliedForSeries(seriesId) > 0) {
      return ClearOutcome.PENDING_NEW_ROWS;
    }
    return readModel.clearQuarantineForLease(seriesId, leaseToken, now)
        ? ClearOutcome.CLEARED
        : ClearOutcome.LEASE_LOST;
  }
}
