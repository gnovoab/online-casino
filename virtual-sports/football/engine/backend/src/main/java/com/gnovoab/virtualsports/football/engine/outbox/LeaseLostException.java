package com.gnovoab.virtualsports.football.engine.outbox;

/**
 * Raised when a guarded write matches zero rows because the writer's single-writer lease token is
 * stale, expired, or reclaimed. The transaction rolls back so no state/outbox row is persisted.
 */
public class LeaseLostException extends RuntimeException {

  public LeaseLostException(String message) {
    super(message);
  }
}
