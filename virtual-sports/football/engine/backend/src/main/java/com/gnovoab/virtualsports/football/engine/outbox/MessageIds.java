package com.gnovoab.virtualsports.football.engine.outbox;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Deterministic event message identifiers so replaying the same seed/state is byte-identical. */
public final class MessageIds {

  private MessageIds() {}

  public static UUID forEvent(String seriesId, long sequenceNumber, OutboxEventType eventType) {
    if (seriesId == null || seriesId.isBlank() || sequenceNumber < 1 || eventType == null) {
      throw new IllegalArgumentException("seriesId, sequenceNumber, and eventType are required");
    }
    String seed = "event:" + seriesId + ":" + sequenceNumber + ":" + eventType.name();
    return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8));
  }

  /** Deterministic per-selection message id (unique within a multi-outcome RESULT event). */
  public static UUID forSelectionResult(UUID resultMessageId, String selectionCode) {
    if (resultMessageId == null || selectionCode == null || selectionCode.isBlank()) {
      throw new IllegalArgumentException("resultMessageId and selectionCode are required");
    }
    String seed = "selection-result:" + resultMessageId + ":" + selectionCode;
    return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8));
  }
}
