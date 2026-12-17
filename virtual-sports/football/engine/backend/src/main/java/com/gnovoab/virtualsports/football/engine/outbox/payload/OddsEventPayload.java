package com.gnovoab.virtualsports.football.engine.outbox.payload;

import com.gnovoab.virtualsports.football.engine.outbox.OutboxEventType;
import java.time.Instant;
import java.util.List;

/** Pre-match ODDS event payload (AsyncAPI OddsEventPayload, additionalProperties=false). */
public record OddsEventPayload(
    int schemaVersion,
    String messageId,
    String seriesId,
    long sequenceNumber,
    OutboxEventType eventType,
    Instant occurredAt,
    OddsSnapshotType snapshotType,
    Instant validUntil,
    long oddsVersion,
    OddsContextInfo info,
    List<OddsMarket> markets) {

  public OddsEventPayload {
    WireValidation.requireSchemaVersion(schemaVersion);
    WireValidation.requireUuid(messageId, "messageId");
    WireValidation.requireId(seriesId, "seriesId");
    if (sequenceNumber < 2) {
      throw new IllegalArgumentException("ODDS sequenceNumber must be at least 2");
    }
    if (eventType != OutboxEventType.ODDS) {
      throw new IllegalArgumentException("eventType must be ODDS");
    }
    WireValidation.requireInstant(occurredAt, "occurredAt");
    if (snapshotType == null) {
      throw new IllegalArgumentException("snapshotType must not be null");
    }
    WireValidation.requireInstant(validUntil, "validUntil");
    if (!validUntil.isAfter(occurredAt)) {
      throw new IllegalArgumentException("validUntil must be after occurredAt");
    }
    if (oddsVersion < 1) {
      throw new IllegalArgumentException("oddsVersion must be at least 1");
    }
    if (info == null) {
      throw new IllegalArgumentException("info must not be null");
    }
    if (markets == null || markets.isEmpty()) {
      throw new IllegalArgumentException("markets must not be empty");
    }
    markets = List.copyOf(markets);
  }
}
