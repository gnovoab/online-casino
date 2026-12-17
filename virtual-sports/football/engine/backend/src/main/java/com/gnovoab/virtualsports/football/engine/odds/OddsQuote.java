package com.gnovoab.virtualsports.football.engine.odds;

import com.gnovoab.virtualsports.football.engine.match.MarketCatalog;
import java.math.BigDecimal;

/** Positive decimal odds quote for the 1X2 market. */
public record OddsQuote(BigDecimal home, BigDecimal draw, BigDecimal away) {

  public OddsQuote {
    requirePositive(home, "home");
    requirePositive(draw, "draw");
    requirePositive(away, "away");
  }

  public BigDecimal oddsFor(String selectionCode) {
    return switch (selectionCode) {
      case MarketCatalog.SELECTION_HOME -> home;
      case MarketCatalog.SELECTION_DRAW -> draw;
      case MarketCatalog.SELECTION_AWAY -> away;
      default -> throw new IllegalArgumentException("Unsupported selection code");
    };
  }

  private static void requirePositive(BigDecimal value, String field) {
    if (value == null || value.signum() <= 0) {
      throw new IllegalArgumentException(field + " odds must be positive");
    }
  }
}
