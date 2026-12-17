package com.gnovoab.virtualsports.football.engine.outbox.payload;

import com.gnovoab.virtualsports.football.engine.outbox.OutboxEventType;
import java.time.Instant;

/** FIXTURE event payload (AsyncAPI FixtureEventPayload, additionalProperties=false). */
public record FixtureEventPayload(
    int schemaVersion,
    String messageId,
    String seriesId,
    long sequenceNumber,
    OutboxEventType eventType,
    Instant occurredAt,
    String competitionId,
    String competitionName,
    String homeTeam,
    String awayTeam,
    Instant kickoffAt) {

  public FixtureEventPayload {
    WireValidation.requireSchemaVersion(schemaVersion);
    WireValidation.requireUuid(messageId, "messageId");
    WireValidation.requireId(seriesId, "seriesId");
    if (sequenceNumber != 1) {
      throw new IllegalArgumentException("FIXTURE sequenceNumber must be 1");
    }
    if (eventType != OutboxEventType.FIXTURE) {
      throw new IllegalArgumentException("eventType must be FIXTURE");
    }
    WireValidation.requireInstant(occurredAt, "occurredAt");
    WireValidation.requireId(competitionId, "competitionId");
    WireValidation.requireText(competitionName, "competitionName", 128);
    WireValidation.requireText(homeTeam, "homeTeam", 128);
    WireValidation.requireText(awayTeam, "awayTeam", 128);
    WireValidation.requireInstant(kickoffAt, "kickoffAt");
  }
}
