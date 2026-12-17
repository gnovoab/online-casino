package com.gnovoab.virtualsports.football.sportsbook.quarantine.dlq;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Exact asyncapi DlqAlertEventPayload envelope (never contains credentials/JWT/PII/stack/SQL). */
public record DlqAlertEventPayload(
    int alertSchemaVersion,
    String originalTopic,
    int partition,
    long offset,
    String seriesId,
    @Nullable String originalKey,
    @Nullable UUID messageId,
    @Nullable Long sequenceNumber,
    @Nullable Integer schemaVersion,
    String errorCode,
    String traceId,
    @Nullable String correlationId,
    Instant quarantinedAt,
    String originalPayload,
    boolean originalPayloadTruncated) {}
