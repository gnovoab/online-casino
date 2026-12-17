package com.gnovoab.virtualsports.football.sportsbook.quarantine;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Full persisted quarantine_buffer row. */
public record QuarantineBufferRow(
    long id,
    String topic,
    int partition,
    long kafkaOffset,
    String seriesId,
    @Nullable UUID messageId,
    @Nullable Long sequenceNumber,
    @Nullable Integer schemaVersion,
    byte[] payload,
    String headersJson,
    @Nullable String errorCode,
    boolean quarantineTrigger,
    @Nullable Instant dlqPublishedAt,
    Instant receivedAt,
    @Nullable Instant appliedAt,
    @Nullable Instant replayedAt,
    @Nullable String replayOutcome) {}
