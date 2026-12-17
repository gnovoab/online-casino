package com.gnovoab.virtualsports.football.engine.match;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Match scheduling port consumed by the league scheduler. */
public interface MatchSchedulingPort {

  FixtureCreationResult createFixtureIfAbsent(FixtureCreationRequest request);

  List<LeaseClaim> claimDueMatches(Instant now);

  boolean renewLease(String seriesId, UUID leaseToken, Instant now);

  boolean progress(String seriesId, UUID leaseToken, Instant now);

  boolean releaseLease(String seriesId, UUID leaseToken);

  record FixtureCreationRequest(
      UUID leagueId, String competitionId, String competitionName, Instant kickoff, Instant now) {}

  record FixtureCreationResult(
      boolean created, @Nullable String seriesId, @Nullable UUID leaseToken) {}

  record LeaseClaim(String seriesId, UUID leaseToken) {}
}
