package com.gnovoab.virtualsports.football.sportsbook.readmodel;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Persisted local match head row. */
public record MatchRow(
    String seriesId,
    String competitionId,
    String competitionName,
    String homeTeam,
    String awayTeam,
    Instant kickoffAt,
    long lastAppliedSequence,
    boolean quarantined,
    @Nullable String quarantineReason,
    @Nullable Instant quarantinedAt,
    ReplayState replayState,
    @Nullable Instant replayRequestedAt,
    @Nullable String replayLeaseOwner,
    @Nullable UUID replayLeaseToken,
    @Nullable Instant replayLeaseExpiresAt,
    Instant createdAt,
    Instant updatedAt) {}
