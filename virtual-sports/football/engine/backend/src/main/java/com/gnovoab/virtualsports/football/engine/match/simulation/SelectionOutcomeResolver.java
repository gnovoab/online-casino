package com.gnovoab.virtualsports.football.engine.match.simulation;

import com.gnovoab.virtualsports.football.engine.match.MarketCatalog;
import com.gnovoab.virtualsports.football.engine.match.SelectionResultValue;

/** Maps a deterministic simulation result to the typed 1X2 selection outcomes. */
public final class SelectionOutcomeResolver {

  public SelectionResultValue resolve(String selectionCode, MatchSimulationResult result) {
    if (result.voided()) {
      return SelectionResultValue.VOID;
    }
    return switch (selectionCode) {
      case MarketCatalog.SELECTION_HOME ->
          result.homeGoals() > result.awayGoals()
              ? SelectionResultValue.WON
              : SelectionResultValue.LOST;
      case MarketCatalog.SELECTION_DRAW ->
          result.homeGoals() == result.awayGoals()
              ? SelectionResultValue.WON
              : SelectionResultValue.LOST;
      case MarketCatalog.SELECTION_AWAY ->
          result.awayGoals() > result.homeGoals()
              ? SelectionResultValue.WON
              : SelectionResultValue.LOST;
      default -> throw new IllegalArgumentException("Unsupported selection code");
    };
  }
}
