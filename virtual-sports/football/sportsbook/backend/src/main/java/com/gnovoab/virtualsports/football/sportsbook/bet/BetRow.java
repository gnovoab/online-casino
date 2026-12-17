package com.gnovoab.virtualsports.football.sportsbook.bet;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Full persisted bets row. */
public record BetRow(
    UUID id,
    UUID playerId,
    String seriesId,
    UUID selectionId,
    String marketId,
    String selectionCode,
    BigDecimal stake,
    BigDecimal acceptedOdds,
    long oddsVersion,
    BigDecimal expectedOdds,
    String clientIdempotencyKey,
    String requestHash,
    BetStatus status,
    @Nullable String failureCode,
    @Nullable Integer failureHttpStatus,
    @Nullable UUID wagerTransactionId,
    @Nullable BigDecimal wagerBalanceAfter,
    @Nullable BigDecimal payoutAmount,
    Instant finalizeDeadline,
    @Nullable String placementLeaseOwner,
    @Nullable UUID placementLeaseToken,
    @Nullable Instant placementLeaseExpiresAt,
    @Nullable Instant reconcileNextAt,
    int reconcileAttempts,
    @Nullable String reconcileLeaseOwner,
    @Nullable UUID reconcileLeaseToken,
    @Nullable Instant reconcileLockedUntil,
    Instant createdAt,
    Instant updatedAt) {}
