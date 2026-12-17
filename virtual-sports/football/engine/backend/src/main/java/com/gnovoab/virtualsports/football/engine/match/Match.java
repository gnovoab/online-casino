package com.gnovoab.virtualsports.football.engine.match;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Persisted match aggregate (lease columns are nullable when no writer holds the lease). */
public record Match(
    String seriesId,
    UUID leagueId,
    String competitionId,
    String competitionName,
    String homeTeam,
    String awayTeam,
    Instant scheduledKickoff,
    Instant kickoffAt,
    MatchState state,
    String rngSeed,
    long lastSequenceNumber,
    @Nullable String leaseOwner,
    @Nullable UUID leaseToken,
    @Nullable Instant leaseExpiresAt,
    Instant createdAt,
    Instant updatedAt) {}
