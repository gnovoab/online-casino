package com.gnovoab.virtualsports.football.engine.outbox.payload;

import com.gnovoab.virtualsports.football.engine.match.SelectionResultValue;

/** One irreversible selection result inside a RESULT event. */
public record SelectionResultOutcome(
    String marketId, String selectionCode, SelectionResultValue result, boolean partial) {

  public SelectionResultOutcome {
    WireValidation.requireId(marketId, "marketId");
    WireValidation.requireId(selectionCode, "selectionCode");
    if (result == null) {
      throw new IllegalArgumentException("result must not be null");
    }
  }
}
