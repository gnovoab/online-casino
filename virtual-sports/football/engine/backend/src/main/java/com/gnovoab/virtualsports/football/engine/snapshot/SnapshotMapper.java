package com.gnovoab.virtualsports.football.engine.snapshot;

import com.gnovoab.virtualsports.football.engine.odds.OddsFormat;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository.MarketRow;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository.MatchRow;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository.ResultRow;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository.SelectionRow;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Maps persisted read rows into consistent snapshot DTO records. */
public final class SnapshotMapper {

  private static final Comparator<MarketRow> MARKET_ORDER =
      Comparator.comparingInt(MarketRow::displayOrder).thenComparing(MarketRow::marketCode);
  private static final Comparator<SelectionRow> SELECTION_ORDER =
      Comparator.comparingInt(SelectionRow::displayOrder)
          .thenComparing(SelectionRow::selectionCode);

  public MatchSnapshot toSnapshot(
      MatchRow match,
      List<MarketRow> markets,
      Map<UUID, List<SelectionRow>> selectionsByMarket,
      Map<UUID, ResultRow> resultsBySelection) {
    List<SnapshotMarket> marketSnapshots =
        markets.stream()
            .sorted(MARKET_ORDER)
            .map(market ->
                new SnapshotMarket(
                    market.marketCode(),
                    market.name(),
                    market.status(),
                    selectionsByMarket.getOrDefault(market.id(), List.of()).stream()
                        .sorted(SELECTION_ORDER)
                        .map(selection ->
                            toSelection(selection, resultsBySelection.get(selection.id())))
                        .toList()))
            .toList();
    return new MatchSnapshot(
        match.seriesId(),
        match.competitionId(),
        match.competitionName(),
        match.homeTeam(),
        match.awayTeam(),
        match.kickoffAt(),
        match.lastSequenceNumber(),
        marketSnapshots);
  }

  private static SnapshotSelection toSelection(SelectionRow selection, @Nullable ResultRow result) {
    SnapshotSelectionResult resultDto =
        result == null
            ? null
            : new SnapshotSelectionResult(
                result.result(), result.partial(), result.recordedAt(), result.sequenceNumber());
    return new SnapshotSelection(
        selection.selectionCode(),
        selection.status(),
        OddsFormat.format(selection.oddsValue()),
        selection.oddsVersion(),
        selection.validUntil(),
        resultDto);
  }
}
