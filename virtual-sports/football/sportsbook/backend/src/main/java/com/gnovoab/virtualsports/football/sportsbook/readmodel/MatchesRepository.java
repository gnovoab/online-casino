package com.gnovoab.virtualsports.football.sportsbook.readmodel;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Persistence for the local matches read-model head (owned exclusively by Sportsbook). */
@Repository
public class MatchesRepository {

  private final JdbcClient jdbc;

  public MatchesRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Optional<MatchRow> findBySeriesId(String seriesId) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM matches WHERE series_id = :seriesId")
        .param("seriesId", seriesId)
        .query(MatchesRepository::map)
        .optional();
  }

  public Optional<MatchRow> lockForUpdate(String seriesId) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM matches WHERE series_id = :seriesId FOR UPDATE")
        .param("seriesId", seriesId)
        .query(MatchesRepository::map)
        .optional();
  }

  public Optional<MatchRow> lockForShare(String seriesId) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM matches WHERE series_id = :seriesId FOR SHARE")
        .param("seriesId", seriesId)
        .query(MatchesRepository::map)
        .optional();
  }

  public List<MatchRow> findQuarantined() {
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM matches WHERE quarantined = true"
                + " AND quarantined_at IS NOT NULL ORDER BY quarantined_at ASC, series_id ASC")
        .query(MatchesRepository::map)
        .list();
  }

  public List<MatchRow> findPage(int limit, long offset) {
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM matches ORDER BY kickoff_at ASC, series_id ASC LIMIT :limit OFFSET :offset")
        .param("limit", limit)
        .param("offset", offset)
        .query(MatchesRepository::map)
        .list();
  }

  public long countAll() {
    Long count = jdbc.sql("SELECT count(*) FROM matches").query(Long.class).single();
    return count == null ? 0L : count;
  }

  public void insertMatch(MatchRow row) {
    jdbc.sql(
            "INSERT INTO matches (series_id, competition_id, competition_name, home_team,"
                + " away_team, kickoff_at, last_applied_sequence, quarantined,"
                + " quarantine_reason, quarantined_at, replay_state, replay_requested_at,"
                + " replay_lease_owner, replay_lease_token, replay_lease_expires_at,"
                + " created_at, updated_at) VALUES (:seriesId, :competitionId,"
                + " :competitionName, :homeTeam, :awayTeam, :kickoffAt, :lastAppliedSequence,"
                + " :quarantined, :quarantineReason, :quarantinedAt, :replayState,"
                + " :replayRequestedAt, :replayLeaseOwner, :replayLeaseToken,"
                + " :replayLeaseExpiresAt, :createdAt, :updatedAt)")
        .param("seriesId", row.seriesId())
        .param("competitionId", row.competitionId())
        .param("competitionName", row.competitionName())
        .param("homeTeam", row.homeTeam())
        .param("awayTeam", row.awayTeam())
        .param("kickoffAt", Timestamp.from(row.kickoffAt()))
        .param("lastAppliedSequence", row.lastAppliedSequence())
        .param("quarantined", row.quarantined())
        .param("quarantineReason", row.quarantineReason())
        .param("quarantinedAt", timestamp(row.quarantinedAt()))
        .param("replayState", row.replayState().name())
        .param("replayRequestedAt", timestamp(row.replayRequestedAt()))
        .param("replayLeaseOwner", row.replayLeaseOwner())
        .param("replayLeaseToken", row.replayLeaseToken())
        .param("replayLeaseExpiresAt", timestamp(row.replayLeaseExpiresAt()))
        .param("createdAt", Timestamp.from(row.createdAt()))
        .param("updatedAt", Timestamp.from(row.updatedAt()))
        .update();
  }

  public void insertQuarantinedPlaceholder(String seriesId, String reason, Instant now) {
    jdbc.sql(
            "INSERT INTO matches (series_id, competition_id, competition_name, home_team,"
                + " away_team, kickoff_at, last_applied_sequence, quarantined,"
                + " quarantine_reason, quarantined_at, replay_state, replay_requested_at,"
                + " replay_lease_owner, replay_lease_token, replay_lease_expires_at,"
                + " created_at, updated_at) VALUES (:seriesId, 'UNKNOWN',"
                + " 'Unknown competition', 'UNKNOWN', 'UNKNOWN', :now, 0, true, :reason,"
                + " :now, 'NONE', NULL, NULL, NULL, NULL, :now, :now)"
                + " ON CONFLICT (series_id) DO NOTHING")
        .param("seriesId", seriesId)
        .param("now", Timestamp.from(now))
        .param("reason", reason)
        .update();
  }

  public void quarantineMatch(String seriesId, String reason, Instant now) {
    jdbc.sql(
            "UPDATE matches SET quarantined = true, quarantine_reason = :reason,"
                + " quarantined_at = COALESCE(quarantined_at, :now), updated_at = :now"
                + " WHERE series_id = :seriesId")
        .param("seriesId", seriesId)
        .param("reason", reason)
        .param("now", Timestamp.from(now))
        .update();
  }

  public void updateFixture(
      String seriesId,
      String competitionId,
      String competitionName,
      String homeTeam,
      String awayTeam,
      Instant kickoffAt,
      long lastAppliedSequence,
      Instant now) {
    jdbc.sql(
            "UPDATE matches SET competition_id = :competitionId,"
                + " competition_name = :competitionName, home_team = :homeTeam,"
                + " away_team = :awayTeam, kickoff_at = :kickoffAt,"
                + " last_applied_sequence = :lastAppliedSequence, updated_at = :now"
                + " WHERE series_id = :seriesId")
        .param("seriesId", seriesId)
        .param("competitionId", competitionId)
        .param("competitionName", competitionName)
        .param("homeTeam", homeTeam)
        .param("awayTeam", awayTeam)
        .param("kickoffAt", Timestamp.from(kickoffAt))
        .param("lastAppliedSequence", lastAppliedSequence)
        .param("now", Timestamp.from(now))
        .update();
  }

  public void updateLastAppliedSequence(String seriesId, long sequence, Instant now) {
    jdbc.sql(
            "UPDATE matches SET last_applied_sequence = :sequence, updated_at = :now"
                + " WHERE series_id = :seriesId")
        .param("seriesId", seriesId)
        .param("sequence", sequence)
        .param("now", Timestamp.from(now))
        .update();
  }

  public List<MatchRow> claimReplayRequests(
      int batchSize, String leaseOwner, Instant now, Instant leaseExpiresAt) {
    List<String> seriesIds =
        jdbc.sql(
                "SELECT series_id FROM matches WHERE quarantined = true"
                    + " AND (replay_state = 'REQUESTED'"
                    + " OR (replay_state = 'IN_PROGRESS'"
                    + " AND (replay_lease_expires_at IS NULL OR replay_lease_expires_at <= :now)))"
                    + " ORDER BY series_id LIMIT :batchSize FOR UPDATE SKIP LOCKED")
            .param("batchSize", batchSize)
            .param("now", Timestamp.from(now))
            .query(String.class)
            .list();
    return seriesIds.stream()
        .map(seriesId -> {
          UUID token = UUID.randomUUID();
          return jdbc.sql(
                  "UPDATE matches SET replay_state = 'IN_PROGRESS',"
                      + " replay_lease_owner = :owner, replay_lease_token = :token,"
                      + " replay_lease_expires_at = :leaseExpiresAt, updated_at = :now"
                      + " WHERE series_id = :seriesId RETURNING "
                      + COLUMNS)
              .param("owner", leaseOwner)
              .param("token", token)
              .param("leaseExpiresAt", Timestamp.from(leaseExpiresAt))
              .param("now", Timestamp.from(now))
              .param("seriesId", seriesId)
              .query(MatchesRepository::map)
              .single();
        })
        .toList();
  }

  public boolean clearQuarantineForLease(String seriesId, UUID leaseToken, Instant now) {
    int updated =
        jdbc.sql(
                "UPDATE matches SET quarantined = false, quarantine_reason = NULL,"
                    + " quarantined_at = NULL, replay_state = 'NONE',"
                    + " replay_requested_at = NULL, replay_lease_owner = NULL,"
                    + " replay_lease_token = NULL, replay_lease_expires_at = NULL,"
                    + " updated_at = :now WHERE series_id = :seriesId AND quarantined = true"
                    + " AND replay_state = 'IN_PROGRESS' AND replay_lease_token = :token")
            .param("now", Timestamp.from(now))
            .param("seriesId", seriesId)
            .param("token", leaseToken)
            .update();
    return updated == 1;
  }

  public boolean resetReplayToNoneForLease(String seriesId, UUID leaseToken, Instant now) {
    int updated =
        jdbc.sql(
                "UPDATE matches SET replay_state = 'NONE', replay_requested_at = NULL,"
                    + " replay_lease_owner = NULL, replay_lease_token = NULL,"
                    + " replay_lease_expires_at = NULL, updated_at = :now"
                    + " WHERE series_id = :seriesId AND replay_state = 'IN_PROGRESS'"
                    + " AND replay_lease_token = :token")
            .param("now", Timestamp.from(now))
            .param("seriesId", seriesId)
            .param("token", leaseToken)
            .update();
    return updated == 1;
  }

  public boolean releaseReplayLeaseForGap(String seriesId, UUID leaseToken, Instant now) {
    int updated =
        jdbc.sql(
                "UPDATE matches SET replay_lease_owner = NULL, replay_lease_token = NULL,"
                    + " replay_lease_expires_at = NULL, updated_at = :now WHERE series_id = :seriesId"
                    + " AND replay_state = 'IN_PROGRESS' AND replay_lease_token = :token")
            .param("now", Timestamp.from(now))
            .param("seriesId", seriesId)
            .param("token", leaseToken)
            .update();
    return updated == 1;
  }

  static @Nullable Timestamp timestamp(@Nullable Instant instant) {
    return instant == null ? null : Timestamp.from(instant);
  }

  static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp value = rs.getTimestamp(column);
    return value == null ? null : value.toInstant();
  }

  static MatchRow map(ResultSet rs, int rowNum) throws SQLException {
    UUID leaseToken = rs.getObject("replay_lease_token", UUID.class);
    return new MatchRow(
        rs.getString("series_id"),
        rs.getString("competition_id"),
        rs.getString("competition_name"),
        rs.getString("home_team"),
        rs.getString("away_team"),
        rs.getTimestamp("kickoff_at").toInstant(),
        rs.getLong("last_applied_sequence"),
        rs.getBoolean("quarantined"),
        rs.getString("quarantine_reason"),
        instant(rs, "quarantined_at"),
        ReplayState.valueOf(rs.getString("replay_state")),
        instant(rs, "replay_requested_at"),
        rs.getString("replay_lease_owner"),
        leaseToken,
        instant(rs, "replay_lease_expires_at"),
        rs.getTimestamp("created_at").toInstant(),
        rs.getTimestamp("updated_at").toInstant());
  }

  static final String COLUMNS =
      "series_id, competition_id, competition_name, home_team, away_team, kickoff_at,"
          + " last_applied_sequence, quarantined, quarantine_reason, quarantined_at,"
          + " replay_state, replay_requested_at, replay_lease_owner, replay_lease_token,"
          + " replay_lease_expires_at, created_at, updated_at";
}
