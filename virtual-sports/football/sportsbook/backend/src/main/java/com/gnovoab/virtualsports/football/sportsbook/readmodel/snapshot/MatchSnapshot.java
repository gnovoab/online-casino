package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultValue;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Point-in-time match snapshot returned by the Engine Snapshot API (read-only recovery input). */
public record MatchSnapshot(
    String seriesId,
    String competitionId,
    String competitionName,
    String homeTeam,
    String awayTeam,
    Instant kickoffAt,
    long lastSequenceNumber,
    List<MarketSnapshot> markets) {

  public MatchSnapshot {
    markets = List.copyOf(markets);
  }

  public record MarketSnapshot(
      String marketId, String name, SelectionStatus status, List<SelectionSnapshot> selections) {
    public MarketSnapshot {
      selections = List.copyOf(selections);
    }
  }

  public record SelectionSnapshot(
      String selectionCode,
      SelectionStatus status,
      BigDecimal odds,
      long oddsVersion,
      Instant validUntil,
      @Nullable ResultSnapshot result) {}

  public record ResultSnapshot(SelectionResultValue result, boolean partial) {}
}
