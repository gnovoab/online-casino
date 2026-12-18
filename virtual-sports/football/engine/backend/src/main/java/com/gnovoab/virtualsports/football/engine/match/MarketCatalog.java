package com.gnovoab.virtualsports.football.engine.match;

import java.util.List;

/** Slice 1 active-market catalog (single 1X2 pre-match market). */
public final class MarketCatalog {

  public static final String MARKET_1X2_CODE = "1X2";
  public static final String MARKET_1X2_NAME = "Match Result (1X2)";
  public static final String SELECTION_HOME = "HOME";
  public static final String SELECTION_DRAW = "DRAW";
  public static final String SELECTION_AWAY = "AWAY";
  public static final List<String> SELECTION_CODES =
      List.of(SELECTION_HOME, SELECTION_DRAW, SELECTION_AWAY);

  private MarketCatalog() {}
}
