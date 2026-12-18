package com.gnovoab.virtualsports.football.sportsbook.feed;

/** Closed static deterministic-poison classification enum (never raw exception text/SQL). */
public enum DlqErrorCode {
  INVALID_JSON,
  UNSUPPORTED_SCHEMA_VERSION,
  MISSING_REQUIRED_FIELD,
  INVALID_EVENT_SCHEMA,
  UNKNOWN_SELECTION,
  SEMANTIC_VALIDATION_ERROR,
  UNATTRIBUTED_KEY
}
