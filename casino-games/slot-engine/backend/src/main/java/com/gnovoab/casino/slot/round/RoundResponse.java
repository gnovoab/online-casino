package com.gnovoab.casino.slot.round;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Contract {@code RoundResponse} (openapi.yaml). Every field is always present; unresolved fields
 * are explicitly {@code null}. Top-level money fields are scale-2 decimals.
 */
public record RoundResponse(
    UUID roundId,
    String gameId,
    RoundStatus status,
    @Nullable String mathModelId,
    @Nullable String mathVersion,
    @Nullable String mathHash,
    BigDecimal totalBet,
    @Nullable BigDecimal totalWin,
    @Nullable BigDecimal balanceAfterWager,
    @Nullable BigDecimal balanceAfterPayout,
    String currency,
    @Nullable List<Map<String, Object>> steps,
    Instant createdAt,
    @Nullable Instant settledAt) {}
