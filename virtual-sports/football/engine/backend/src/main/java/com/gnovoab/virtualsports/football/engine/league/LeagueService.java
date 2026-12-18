package com.gnovoab.virtualsports.football.engine.league;

import com.gnovoab.virtualsports.football.engine.league.persistence.LeagueRepository;
import com.gnovoab.virtualsports.football.engine.shared.PostgresAdvisoryLocks;
import com.gnovoab.virtualsports.football.engine.simulation.SeedDerivation;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ensures exactly one active Slice 1 league exists. A transaction-scoped advisory lock serializes
 * racing schedulers; the unique active-league index is the database backstop.
 */
@Service
public class LeagueService {

  private static final long LEAGUE_LOCK_KEY =
      SeedDerivation.deriveLong("engine", "league", "active");

  private final LeagueRepository repository;
  private final LeagueProperties properties;
  private final JdbcClient jdbcClient;

  public LeagueService(
      LeagueRepository repository, LeagueProperties properties, JdbcClient jdbcClient) {
    this.repository = repository;
    this.properties = properties;
    this.jdbcClient = jdbcClient;
  }

  @Transactional
  public League ensureActiveLeague(Instant now) {
    PostgresAdvisoryLocks.acquireXactLock(jdbcClient, LEAGUE_LOCK_KEY);
    Optional<League> existing = repository.findActive();
    if (existing.isPresent()) {
      return existing.get();
    }
    League league =
        new League(
            UUID.nameUUIDFromBytes(
                ("league:" + properties.code()).getBytes(StandardCharsets.UTF_8)),
            properties.code(),
            properties.name(),
            properties.season(),
            "ACTIVE",
            now);
    repository.insertIfAbsent(league);
    return repository
        .findActive()
        .orElseThrow(() -> new IllegalStateException("Active league could not be created"));
  }
}
