package com.gnovoab.virtualsports.football.engine.snapshot;

import com.gnovoab.virtualsports.football.engine.match.MarketStatus;
import java.util.List;

/** Current market state in a consistent match snapshot. */
public record SnapshotMarket(
    String marketId, String name, MarketStatus status, List<SnapshotSelection> selections) {

  public SnapshotMarket {
    selections = List.copyOf(selections);
  }
}
