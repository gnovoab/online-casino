package com.gnovoab.virtualsports.football.engine.snapshot;

/** Unknown or malformed seriesId (fails closed with 404 MATCH_NOT_FOUND). */
public class MatchNotFoundException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public MatchNotFoundException() {
    super("Match not found");
  }
}
