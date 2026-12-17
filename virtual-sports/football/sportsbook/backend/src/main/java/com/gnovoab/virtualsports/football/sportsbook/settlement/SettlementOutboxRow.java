package com.gnovoab.virtualsports.football.sportsbook.settlement;

import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Full persisted settlement_outbox row. */
public record SettlementOutboxRow(
    UUID id,
    UUID betId,
    UUID playerId,
    OutboxOperation operation,
    @Nullable RefundReason refundReason,
    BigDecimal amount,
    String idempotencyKey,
    OutboxStatus status,
    int attemptCount,
    Instant nextAttemptAt,
    @Nullable Instant lockedUntil,
    @Nullable String leaseOwner,
    @Nullable UUID leaseToken,
    @Nullable String lastErrorCode,
    @Nullable String traceParent,
    @Nullable String traceState,
    @Nullable String correlationId,
    Instant createdAt,
    @Nullable Instant completedAt) {}
