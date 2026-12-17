package com.gnovoab.virtualsports.football.engine.outbox.payload;

import com.gnovoab.virtualsports.football.engine.match.MarketStatus;
import java.util.List;

/** Market entry in a full active-market pre-match odds snapshot. */
public record OddsMarket(
    String marketId, String name, MarketStatus status, List<OddsSelection> selections) {

  public OddsMarket {
    WireValidation.requireId(marketId, "marketId");
    WireValidation.requireText(name, "name", 128);
    if (status == null) {
      throw new IllegalArgumentException("status must not be null");
    }
    if (selections == null || selections.isEmpty()) {
      throw new IllegalArgumentException("selections must not be empty");
    }
    selections = List.copyOf(selections);
  }
}
