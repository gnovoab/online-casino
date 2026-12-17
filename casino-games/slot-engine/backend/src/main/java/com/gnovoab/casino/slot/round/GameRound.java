package com.gnovoab.casino.slot.round;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Domain snapshot of one persisted {@code game_rounds} row (internal minor-unit amounts). */
public record GameRound(
    UUID id,
    UUID playerId,
    String gameId,
    String clientIdempotencyKey,
    String requestHash,
    RoundStatus status,
    long coinValueMinorUnits,
    long totalBetMinorUnits,
    @Nullable Long totalWinMinorUnits,
    @Nullable String mathModelId,
    @Nullable String mathVersion,
    @Nullable String mathHash,
    @Nullable String stepsJson,
    @Nullable Long balanceAfterWagerMinorUnits,
    @Nullable Long balanceAfterPayoutMinorUnits,
    @Nullable String failureCode,
    @Nullable Integer failureHttpStatus,
    int attemptCount,
    @Nullable Instant nextRetryAt,
    @Nullable Instant lockedUntil,
    @Nullable String leaseOwner,
    @Nullable UUID leaseToken,
    Instant createdAt,
    Instant updatedAt,
    @Nullable Instant settledAt) {}
