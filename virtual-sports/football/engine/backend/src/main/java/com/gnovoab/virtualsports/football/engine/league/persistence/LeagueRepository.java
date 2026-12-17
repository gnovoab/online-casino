package com.gnovoab.virtualsports.football.engine.league.persistence;

import com.gnovoab.virtualsports.football.engine.league.League;
import com.gnovoab.virtualsports.football.engine.shared.JdbcTimes;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Persistence for the single active league row. */
@Repository
public class LeagueRepository {

  private final JdbcClient jdbcClient;

  public LeagueRepository(JdbcClient jdbcClient) {
    this.jdbcClient = jdbcClient;
  }

  public Optional<League> findActive() {
    return jdbcClient
        .sql(
            """
            SELECT id, code, name, season, status, created_at
            FROM leagues
            WHERE status = 'ACTIVE'
            ORDER BY created_at, id
            LIMIT 1
            """)
        .query((rs, rowNum) ->
            new League(
                UUID.fromString(rs.getString("id")),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("season"),
                rs.getString("status"),
                JdbcTimes.instant(rs, "created_at")))
        .optional();
  }

  /** Insert-if-absent so a racing caller never creates a second league row. */
  public void insertIfAbsent(League league) {
    jdbcClient
        .sql(
            """
            INSERT INTO leagues (id, code, name, season, status, created_at)
            VALUES (CAST(:id AS uuid), :code, :name, :season, :status, :createdAt)
            ON CONFLICT DO NOTHING
            """)
        .param("id", league.id().toString())
        .param("code", league.code())
        .param("name", league.name())
        .param("season", league.season())
        .param("status", league.status())
        .param("createdAt", JdbcTimes.toDb(league.createdAt()))
        .update();
  }
}
