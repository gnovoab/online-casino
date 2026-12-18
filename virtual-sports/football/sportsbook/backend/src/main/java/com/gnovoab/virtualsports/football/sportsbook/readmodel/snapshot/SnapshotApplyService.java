package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetStateMachine;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MarketSelectionRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.ReplayState;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Applies a point-in-time Engine match snapshot inside one short transaction (lock order: matches
 * FOR UPDATE -> market_selections FOR UPDATE ordered -> selection_results -> bets). Monotonic
 * fencing ignores snapshots whose lastSequenceNumber does not advance local state; quarantined or
 * replaying matches are never mutated by snapshots so buffered replay remains authoritative.
 */
@Service
public class SnapshotApplyService {

  private final MatchReadModelService readModel;
  private final BetStateMachine betStateMachine;

  public SnapshotApplyService(MatchReadModelService readModel, BetStateMachine betStateMachine) {
    this.readModel = readModel;
    this.betStateMachine = betStateMachine;
  }

  @Transactional
  public SnapshotApplyResult applySnapshot(MatchSnapshot snapshot, Instant now) {
    return applySnapshot(snapshot, WalletCallContext.empty(), now);
  }

  @Transactional
  public SnapshotApplyResult applySnapshot(
      MatchSnapshot snapshot, WalletCallContext context, Instant now) {
    String seriesId = snapshot.seriesId();
    WalletCallContext outboxContext = context.sanitizedOrRecovery();
    Optional<MatchRow> existingOpt = readModel.lockMatchForUpdate(seriesId);
    if (existingOpt.isPresent()) {
      MatchRow existing = existingOpt.get();
      boolean replayGapRecovery =
          existing.quarantined() && existing.replayState() == ReplayState.IN_PROGRESS;
      if ((existing.quarantined() || existing.replayState() != ReplayState.NONE)
          && !replayGapRecovery) {
        return new SnapshotApplyResult(false, existing.lastAppliedSequence(), true);
      }
      if (snapshot.lastSequenceNumber() <= existing.lastAppliedSequence()) {
        return new SnapshotApplyResult(false, existing.lastAppliedSequence(), false);
      }
      readModel.updateFixture(
          seriesId,
          snapshot.competitionId(),
          snapshot.competitionName(),
          snapshot.homeTeam(),
          snapshot.awayTeam(),
          snapshot.kickoffAt(),
          snapshot.lastSequenceNumber(),
          now);
    } else {
      readModel.insertMatch(
          new MatchRow(
              seriesId,
              snapshot.competitionId(),
              snapshot.competitionName(),
              snapshot.homeTeam(),
              snapshot.awayTeam(),
              snapshot.kickoffAt(),
              snapshot.lastSequenceNumber(),
              false,
              null,
              null,
              ReplayState.NONE,
              null,
              null,
              null,
              null,
              now,
              now));
    }
    List<MarketSelectionRow> existingSelections =
        readModel.lockSelectionsForUpdateOrdered(seriesId);
    Map<String, MarketSelectionRow> existingByKey = new LinkedHashMap<>();
    for (MarketSelectionRow row : existingSelections) {
      existingByKey.put(key(row.marketId(), row.selectionCode()), row);
    }
    Set<String> presentKeys = new HashSet<>();
    for (MatchSnapshot.MarketSnapshot market : snapshot.markets()) {
      for (MatchSnapshot.SelectionSnapshot selection : market.selections()) {
        String key = key(market.marketId(), selection.selectionCode());
        presentKeys.add(key);
        SelectionStatus effectiveStatus =
            selection.status() != SelectionStatus.OPEN ? selection.status() : market.status();
        readModel.upsertSelection(
            seriesId,
            market.marketId(),
            market.name(),
            selection.selectionCode(),
            effectiveStatus,
            selection.odds(),
            selection.oddsVersion(),
            selection.validUntil(),
            snapshot.lastSequenceNumber(),
            now);
        if (selection.result() != null) {
          Optional<MarketSelectionRow> rowOpt =
              readModel.findSelection(seriesId, market.marketId(), selection.selectionCode());
          if (rowOpt.isPresent()) {
            UUID selectionId = rowOpt.get().id();
            boolean inserted =
                readModel.insertResultOnce(
                    new SelectionResultRow(
                        selectionId,
                        selection.result().result(),
                        selection.result().partial(),
                        now,
                        snapshot.lastSequenceNumber(),
                        snapshotResultMessageId(
                            seriesId, selectionId, snapshot.lastSequenceNumber())));
            if (inserted) {
              betStateMachine.settleOpenBetsForSelection(
                  selectionId, selection.result().result(), now, outboxContext);
            }
          }
        }
      }
    }
    for (Map.Entry<String, MarketSelectionRow> entry : existingByKey.entrySet()) {
      if (!presentKeys.contains(entry.getKey())) {
        readModel.markSelectionSuspended(entry.getValue().id(), snapshot.lastSequenceNumber(), now);
      }
    }
    return new SnapshotApplyResult(true, snapshot.lastSequenceNumber(), false);
  }

  private static UUID snapshotResultMessageId(String seriesId, UUID selectionId, long sequence) {
    return UUID.nameUUIDFromBytes(
        ("snapshot-result:" + seriesId + ":" + selectionId + ":" + sequence)
            .getBytes(StandardCharsets.UTF_8));
  }

  private static String key(String marketId, String selectionCode) {
    return marketId + "|" + selectionCode;
  }
}
