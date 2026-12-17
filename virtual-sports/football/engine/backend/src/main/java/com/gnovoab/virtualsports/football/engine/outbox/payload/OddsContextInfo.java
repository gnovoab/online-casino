package com.gnovoab.virtualsports.football.engine.outbox.payload;

/** Required contextual info object on every Slice 1 ODDS snapshot (all four keys mandatory). */
public record OddsContextInfo(String sc, String co, String pl, String plsc) {

  public OddsContextInfo {
    WireValidation.requireText(sc, "sc", 128);
    WireValidation.requireText(co, "co", 128);
    WireValidation.requireText(pl, "pl", 128);
    WireValidation.requireText(plsc, "plsc", 128);
  }
}
