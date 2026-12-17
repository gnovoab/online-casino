package com.gnovoab.virtualsports.football.engine.outbox.payload;

import com.gnovoab.virtualsports.football.engine.outbox.OutboxEventType;
import java.time.Instant;
import java.util.List;

/** RESULT event payload (AsyncAPI ResultEventPayload, additionalProperties=false). */
public record ResultEventPayload(
    int schemaVersion,
    String messageId,
    String seriesId,
    long sequenceNumber,
    OutboxEventType eventType,
    Instant occurredAt,
    List<SelectionResultOutcome> results) {

  public ResultEventPayload {
    WireValidation.requireSchemaVersion(schemaVersion);
    WireValidation.requireUuid(messageId, "messageId");
    WireValidation.requireId(seriesId, "seriesId");
    if (sequenceNumber < 2) {
      throw new IllegalArgumentException("RESULT sequenceNumber must be at least 2");
    }
    if (eventType != OutboxEventType.RESULT) {
      throw new IllegalArgumentException("eventType must be RESULT");
    }
    WireValidation.requireInstant(occurredAt, "occurredAt");
    if (results == null || results.isEmpty()) {
      throw new IllegalArgumentException("results must not be empty");
    }
    results = List.copyOf(results);
  }
}
