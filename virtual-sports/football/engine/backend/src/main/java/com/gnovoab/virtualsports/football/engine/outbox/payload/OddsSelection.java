package com.gnovoab.virtualsports.football.engine.outbox.payload;

import com.gnovoab.virtualsports.football.engine.match.MarketStatus;

/** Selection entry in a pre-match odds snapshot with typed status and string decimal odds. */
public record OddsSelection(String selectionCode, MarketStatus status, String odds) {

  public OddsSelection {
    WireValidation.requireId(selectionCode, "selectionCode");
    if (status == null) {
      throw new IllegalArgumentException("status must not be null");
    }
    WireValidation.requireDecimalOdds(odds, "odds");
  }
}
