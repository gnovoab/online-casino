package com.gnovoab.virtualsports.football.engine.snapshot;

import java.time.Instant;
import java.util.List;

/** Consistent point-in-time snapshot for one match at lastSequenceNumber. */
public record MatchSnapshot(
    String seriesId,
    String competitionId,
    String competitionName,
    String homeTeam,
    String awayTeam,
    Instant kickoffAt,
    long lastSequenceNumber,
    List<SnapshotMarket> markets) {

  public MatchSnapshot {
    markets = List.copyOf(markets);
  }
}
