package com.gnovoab.virtualsports.football.sportsbook.feed;

/** Transient sequence gap signal: never quarantined, never commits the gap offset. */
public class SequenceGapException extends RuntimeException {

  private final String seriesId;
  private final long expectedSequence;
  private final long actualSequence;

  public SequenceGapException(String seriesId, long expected, long actual) {
    super("Sequence gap for series " + seriesId + ": expected " + expected + " got " + actual);
    this.seriesId = seriesId;
    this.expectedSequence = expected;
    this.actualSequence = actual;
  }

  public String seriesId() {
    return seriesId;
  }

  public long expectedSequence() {
    return expectedSequence;
  }

  public long actualSequence() {
    return actualSequence;
  }
}
