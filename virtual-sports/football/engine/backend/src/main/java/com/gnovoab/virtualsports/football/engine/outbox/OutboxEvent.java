package com.gnovoab.virtualsports.football.engine.outbox;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Persisted outbox row / event envelope (ordered by {@code id}). */
public record OutboxEvent(
    long id,
    String topic,
    String messageKey,
    String seriesId,
    OutboxEventType eventType,
    int schemaVersion,
    long sequenceNumber,
    UUID messageId,
    String payloadJson,
    OutboxHeaders headers,
    Instant createdAt,
    @Nullable Instant publishedAt,
    int publishAttempts) {}
