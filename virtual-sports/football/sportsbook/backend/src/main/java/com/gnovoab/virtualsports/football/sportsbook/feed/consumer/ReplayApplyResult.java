package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

/** Outcome of applying one buffered row during quarantine replay. */
public enum ReplayApplyResult {
  APPLIED,
  FENCED,
  FAILED,
  LEASE_LOST
}
