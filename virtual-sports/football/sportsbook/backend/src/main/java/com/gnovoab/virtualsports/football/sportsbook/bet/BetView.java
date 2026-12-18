package com.gnovoab.virtualsports.football.sportsbook.bet;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Honest bet resource view used by BetResponse mapping (failureHttpStatus never exposed). */
public record BetView(
    UUID betId,
    BetStatus status,
    String currency,
    String seriesId,
    String marketId,
    String selectionCode,
    BigDecimal stake,
    String acceptedOdds,
    long oddsVersion,
    @Nullable BigDecimal payoutAmount,
    @Nullable String failureCode,
    String homeTeam,
    String awayTeam,
    Instant kickoffAt,
    Instant createdAt,
    Instant updatedAt) {}
