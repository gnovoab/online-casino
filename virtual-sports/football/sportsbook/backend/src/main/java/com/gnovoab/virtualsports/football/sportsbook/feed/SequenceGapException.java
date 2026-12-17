package com.gnovoab.virtualsports.football.sportsbook.feed;

/** Transient sequence gap signal: never quarantined, never commits the gap offset. */
public class SequenceGapException extends RuntimeException {

  public SequenceGapException(String seriesId, long expected, long actual) {
    super("Sequence gap for series " + seriesId + ": expected " + expected + " got " + actual);
  }
}
