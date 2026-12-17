package com.gnovoab.virtualsports.football.sportsbook.feed;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Deterministic poison signal carrying safe classification + best-effort metadata (no raw data).
 */
public class FeedPoisonException extends RuntimeException {

  private final DlqErrorCode errorCode;
  private final @Nullable UUID messageId;
  private final @Nullable Long sequenceNumber;
  private final @Nullable Integer schemaVersion;

  public FeedPoisonException(
      DlqErrorCode errorCode,
      @Nullable UUID messageId,
      @Nullable Long sequenceNumber,
      @Nullable Integer schemaVersion) {
    super(errorCode.name());
    this.errorCode = errorCode;
    this.messageId = messageId;
    this.sequenceNumber = sequenceNumber;
    this.schemaVersion = schemaVersion;
  }

  public FeedPoisonException(
      DlqErrorCode errorCode,
      UUID messageId,
      long sequenceNumber,
      int schemaVersion,
      String seriesId) {
    this(errorCode, messageId, Long.valueOf(sequenceNumber), Integer.valueOf(schemaVersion));
  }

  public DlqErrorCode errorCode() {
    return errorCode;
  }

  public @Nullable UUID messageId() {
    return messageId;
  }

  public @Nullable Long sequenceNumber() {
    return sequenceNumber;
  }

  public @Nullable Integer schemaVersion() {
    return schemaVersion;
  }
}
