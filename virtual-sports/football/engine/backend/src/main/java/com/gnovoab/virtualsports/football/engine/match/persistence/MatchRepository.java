package com.gnovoab.virtualsports.football.engine.match.persistence;

import com.gnovoab.virtualsports.football.engine.match.Match;
import com.gnovoab.virtualsports.football.engine.match.MatchState;
import com.gnovoab.virtualsports.football.engine.outbox.LeaseLostException;
import com.gnovoab.virtualsports.football.engine.shared.JdbcTimes;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Persistence and single-writer lease operations for {@code matches}. Global lock order for the
 * Engine: {@code matches} row (lease fence) → {@code markets} → {@code selections} → {@code
 * selection_results} → {@code outbox_events}.
 */
@Repository
public class MatchRepository {

  private final JdbcClient jdbcClient;

  public MatchRepository(JdbcClient jdbcClient) {
    this.jdbcClient = jdbcClient;
  }

  public boolean existsByLeagueAndKickoff(UUID leagueId, Instant kickoff) {
    return jdbcClient
            .sql(
                """
                SELECT count(*) FROM matches
                WHERE league_id = CAST(:leagueId AS uuid)
                  AND scheduled_kickoff = :kickoff
                """)
            .param("leagueId", leagueId.toString())
            .param("kickoff", JdbcTimes.toDb(kickoff))
            .query(Long.class)
            .single()
        > 0;
  }

  public Optional<Match> findBySeriesId(String seriesId) {
    return jdbcClient
        .sql(
            """
            SELECT series_id, league_id, competition_id, competition_name, home_team, away_team,
                   scheduled_kickoff, kickoff_at, state, rng_seed, last_sequence_number,
                   lease_owner, lease_token, lease_expires_at, created_at, updated_at
            FROM matches
            WHERE series_id = :seriesId
            """)
        .param("seriesId", seriesId)
        .query((rs, rowNum) -> mapMatch(rs))
        .optional();
  }

  public void insert(Match match) {
    jdbcClient
        .sql(
            """
            INSERT INTO matches (
                series_id, league_id, home_team, away_team, scheduled_kickoff, kickoff_at,
                state, rng_seed, last_sequence_number, lease_owner, lease_token, lease_expires_at,
                created_at, updated_at, competition_id, competition_name
            ) VALUES (
                :seriesId, CAST(:leagueId AS uuid), :homeTeam, :awayTeam, :scheduledKickoff,
                :kickoffAt, :state, :rngSeed, :lastSequenceNumber, :leaseOwner,
                CAST(:leaseToken AS uuid), :leaseExpiresAt, :createdAt, :updatedAt,
                :competitionId, :competitionName
            )
            """)
        .param("seriesId", match.seriesId())
        .param("leagueId", match.leagueId().toString())
        .param("homeTeam", match.homeTeam())
        .param("awayTeam", match.awayTeam())
        .param("scheduledKickoff", JdbcTimes.toDb(match.scheduledKickoff()))
        .param("kickoffAt", JdbcTimes.toDb(match.kickoffAt()))
        .param("state", match.state().name())
        .param("rngSeed", match.rngSeed())
        .param("lastSequenceNumber", match.lastSequenceNumber())
        .param("leaseOwner", match.leaseOwner())
        .param("leaseToken", match.leaseToken() == null ? null : match.leaseToken().toString())
        .param(
            "leaseExpiresAt",
            match.leaseExpiresAt() == null ? null : JdbcTimes.toDb(match.leaseExpiresAt()))
        .param("createdAt", JdbcTimes.toDb(match.createdAt()))
        .param("updatedAt", JdbcTimes.toDb(match.updatedAt()))
        .param("competitionId", match.competitionId())
        .param("competitionName", match.competitionName())
        .update();
  }

  /**
   * Fences a state transition: acquires the match row lock and verifies the writer's lease token is
   * current and unexpired. A stale writer matches zero rows and receives {@link
   * LeaseLostException}.
   */
  public void fenceRow(String seriesId, UUID leaseToken, Instant now) {
    int updated =
        jdbcClient
            .sql(
                """
                UPDATE matches
                SET lease_owner = lease_owner
                WHERE series_id = :seriesId
                  AND lease_token = CAST(:leaseToken AS uuid)
                  AND lease_expires_at > :now
                """)
            .param("seriesId", seriesId)
            .param("leaseToken", leaseToken.toString())
            .param("now", JdbcTimes.toDb(now))
            .update();
    if (updated != 1) {
      throw new LeaseLostException("Match lease lost before state transition");
    }
  }

  public void transitionState(
      String seriesId, UUID leaseToken, MatchState expectedFrom, MatchState to, Instant now) {
    int updated =
        jdbcClient
            .sql(
                """
                UPDATE matches
                SET state = :to, updated_at = :now
                WHERE series_id = :seriesId
                  AND lease_token = CAST(:leaseToken AS uuid)
                  AND lease_expires_at > :now
                  AND state = :expectedFrom
                """)
            .param("to", to.name())
            .param("now", JdbcTimes.toDb(now))
            .param("seriesId", seriesId)
            .param("leaseToken", leaseToken.toString())
            .param("expectedFrom", expectedFrom.name())
            .update();
    if (updated != 1) {
      throw new LeaseLostException("Match lease or state changed before transition");
    }
  }

  /** Renews the lease while the token is still current and unexpired. */
  public boolean renewLease(String seriesId, UUID leaseToken, Instant now, Instant newExpiry) {
    return jdbcClient
            .sql(
                """
                UPDATE matches
                SET lease_expires_at = :newExpiry
                WHERE series_id = :seriesId
                  AND lease_token = CAST(:leaseToken AS uuid)
                  AND lease_expires_at > :now
                """)
            .param("newExpiry", JdbcTimes.toDb(newExpiry))
            .param("seriesId", seriesId)
            .param("leaseToken", leaseToken.toString())
            .param("now", JdbcTimes.toDb(now))
            .update()
        == 1;
  }

  /** Releases the lease only when the caller still owns the token. */
  public boolean releaseLease(String seriesId, UUID leaseToken) {
    return jdbcClient
            .sql(
                """
                UPDATE matches
                SET lease_owner = NULL, lease_token = NULL, lease_expires_at = NULL
                WHERE series_id = :seriesId
                  AND lease_token = CAST(:leaseToken AS uuid)
                """)
            .param("seriesId", seriesId)
            .param("leaseToken", leaseToken.toString())
            .update()
        == 1;
  }

  /**
   * Claims due matches with {@code FOR UPDATE SKIP LOCKED} and assigns a fresh fenced lease token.
   * Racing scheduler instances never claim the same match in the same poll.
   */
  public List<LeaseClaim> claimDueMatches(
      Instant now,
      Instant creationCutoff,
      Instant oddsRefreshCutoff,
      Instant resultCutoff,
      int limit,
      String leaseOwner,
      Instant leaseExpiresAt) {
    return jdbcClient
        .sql(
            """
            WITH due AS (
                SELECT series_id
                FROM matches
                WHERE (lease_expires_at IS NULL OR lease_expires_at <= :now)
                  AND (
                      (state = 'SCHEDULED' AND scheduled_kickoff <= :creationCutoff)
                      OR (state = 'PRE_MATCH' AND kickoff_at <= :now)
                      OR (state = 'PRE_MATCH' AND kickoff_at > :now AND updated_at <= :refreshCutoff)
                      OR (state = 'CLOSED' AND kickoff_at <= :resultCutoff)
                  )
                ORDER BY scheduled_kickoff, series_id
                FOR UPDATE SKIP LOCKED
                LIMIT :limit
            )
            UPDATE matches m
            SET lease_owner = :leaseOwner,
                lease_token = gen_random_uuid(),
                lease_expires_at = :leaseExpiresAt
            FROM due
            WHERE m.series_id = due.series_id
            RETURNING m.series_id, m.lease_token
            """)
        .param("now", JdbcTimes.toDb(now))
        .param("creationCutoff", JdbcTimes.toDb(creationCutoff))
        .param("refreshCutoff", JdbcTimes.toDb(oddsRefreshCutoff))
        .param("resultCutoff", JdbcTimes.toDb(resultCutoff))
        .param("limit", limit)
        .param("leaseOwner", leaseOwner)
        .param("leaseExpiresAt", JdbcTimes.toDb(leaseExpiresAt))
        .query((rs, rowNum) ->
            new LeaseClaim(rs.getString("series_id"), UUID.fromString(rs.getString("lease_token"))))
        .list();
  }

  private static Match mapMatch(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new Match(
        rs.getString("series_id"),
        UUID.fromString(rs.getString("league_id")),
        rs.getString("competition_id"),
        rs.getString("competition_name"),
        rs.getString("home_team"),
        rs.getString("away_team"),
        JdbcTimes.instant(rs, "scheduled_kickoff"),
        JdbcTimes.instant(rs, "kickoff_at"),
        MatchState.valueOf(rs.getString("state")),
        rs.getString("rng_seed"),
        rs.getLong("last_sequence_number"),
        rs.getString("lease_owner"),
        rs.getString("lease_token") == null ? null : UUID.fromString(rs.getString("lease_token")),
        JdbcTimes.nullableInstant(rs, "lease_expires_at"),
        JdbcTimes.instant(rs, "created_at"),
        JdbcTimes.instant(rs, "updated_at"));
  }

  public record LeaseClaim(String seriesId, UUID leaseToken) {}
}
