package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

/** Outcome of applying one validated live event in its short transaction. */
public enum ApplyOutcome {
  APPLIED,
  BUFFERED,
  FENCED,
  DUPLICATE_NOOP
}
