package com.gnovoab.virtualsports.football.engine.league;

import com.gnovoab.virtualsports.football.engine.match.MatchSchedulingPort;
import com.gnovoab.virtualsports.football.engine.match.MatchSchedulingPort.FixtureCreationRequest;
import com.gnovoab.virtualsports.football.engine.match.MatchSchedulingPort.FixtureCreationResult;
import com.gnovoab.virtualsports.football.engine.match.MatchSchedulingPort.LeaseClaim;
import com.gnovoab.virtualsports.football.engine.outbox.LeaseLostException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * Single-league scheduler: ensures one active league, creates the due fixture for the next
 * 90-minute slot, and progresses claimed matches under fenced single-writer leases. Uses the
 * injected {@link Clock} for every timestamp.
 */
@Service
public class LeagueScheduler {

  private static final Logger LOG = LoggerFactory.getLogger(LeagueScheduler.class);

  private final Clock clock;
  private final LeagueService leagueService;
  private final MatchSchedulingPort matchSchedulingPort;
  private final FixtureSchedule fixtureSchedule;
  private Optional<Instant> lastHandledKickoff = Optional.empty();
  private Optional<Instant> lastSkippedKickoff = Optional.empty();
  private Instant lastTickAt = Instant.MIN;

  public LeagueScheduler(
      Clock clock,
      LeagueService leagueService,
      MatchSchedulingPort matchSchedulingPort,
      FixtureSchedule fixtureSchedule) {
    this.clock = clock;
    this.leagueService = leagueService;
    this.matchSchedulingPort = matchSchedulingPort;
    this.fixtureSchedule = fixtureSchedule;
  }

  /** Runs one scheduler tick; DB lock timeouts abort the tick so the runner backs off. */
  public void tick() {
    Instant now = clock.instant();
    if (now.isBefore(lastTickAt)) {
      lastHandledKickoff = Optional.empty();
      lastSkippedKickoff = Optional.empty();
    }
    lastTickAt = now;
    League league = leagueService.ensureActiveLeague(now);
    Optional<Instant> dueKickoff = fixtureSchedule.dueKickoff(now);
    if (dueKickoff.isPresent()) {
      lastSkippedKickoff = Optional.empty();
      Instant kickoff = dueKickoff.get();
      if (!lastHandledKickoff.equals(Optional.of(kickoff))) {
        FixtureCreationResult creation =
            matchSchedulingPort.createFixtureIfAbsent(
                new FixtureCreationRequest(
                    league.id(), league.code(), league.name(), kickoff, now));
        lastHandledKickoff = Optional.of(kickoff);
        if (creation.created() && creation.seriesId() != null && creation.leaseToken() != null) {
          runWithLease(creation.seriesId(), creation.leaseToken(), now);
        }
      }
    } else {
      Instant next = fixtureSchedule.nextKickoff(now);
      if (now.isAfter(fixtureSchedule.creationDueAt(next))
          && !lastSkippedKickoff.equals(Optional.of(next))
          && !lastHandledKickoff.equals(Optional.of(next))) {
        LOG.warn(
            "Skipping imminent fixture slot kickoff={} at now={}: creation window elapsed",
            next,
            now);
        lastSkippedKickoff = Optional.of(next);
      }
    }
    List<LeaseClaim> claims = matchSchedulingPort.claimDueMatches(now);
    for (LeaseClaim claim : claims) {
      try {
        runWithLease(claim.seriesId(), claim.leaseToken(), now);
      } catch (DataAccessException ex) {
        LOG.warn("Claim failed {} {}", claim.seriesId(), ex.getClass().getSimpleName());
      }
    }
  }

  private void runWithLease(String seriesId, UUID leaseToken, Instant now) {
    try {
      matchSchedulingPort.renewLease(seriesId, leaseToken, now);
      matchSchedulingPort.progress(seriesId, leaseToken, now);
    } catch (LeaseLostException ex) {
      LOG.debug("Lease lost for seriesId={}; skipping stale transition", seriesId);
    } finally {
      releaseQuietly(seriesId, leaseToken);
    }
  }

  private void releaseQuietly(String seriesId, UUID leaseToken) {
    try {
      matchSchedulingPort.releaseLease(seriesId, leaseToken);
    } catch (DataAccessException ex) {
      LOG.warn(
          "Lease release failed for seriesId={} cause={}", seriesId, ex.getClass().getSimpleName());
    }
  }
}
