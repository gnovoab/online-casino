package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

/**
 * Fail-closed Engine Snapshot API error carrying only a static classification and HTTP status (no
 * tokens, response bodies, or URLs). Callers retry with bounded backoff for retryable failures.
 */
public class SnapshotRecoveryException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public enum Kind {
    TRANSPORT,
    UNAUTHORIZED,
    UNAVAILABLE,
    INVALID_RESPONSE
  }

  private final Kind kind;
  private final int httpStatus;

  public SnapshotRecoveryException(Kind kind, int httpStatus, String message) {
    super(message);
    this.kind = kind;
    this.httpStatus = httpStatus;
  }

  public Kind kind() {
    return kind;
  }

  public int httpStatus() {
    return httpStatus;
  }
}
