package com.gnovoab.virtualsports.football.engine.snapshot.persistence;

import com.gnovoab.virtualsports.football.engine.match.MarketStatus;
import com.gnovoab.virtualsports.football.engine.match.SelectionResultValue;
import com.gnovoab.virtualsports.football.engine.shared.JdbcTimes;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Read-only snapshot queries over matches/markets/selections/selection_results (never mutates). */
@Repository
public class SnapshotQueryRepository {

  private final JdbcClient jdbcClient;

  public SnapshotQueryRepository(JdbcClient jdbcClient) {
    this.jdbcClient = jdbcClient;
  }

  public long countActiveMatches() {
    return jdbcClient
        .sql("SELECT count(*) FROM matches WHERE state <> 'SETTLED'")
        .query(Long.class)
        .single();
  }

  public List<MatchRow> findActiveMatches(int limit, long offset) {
    return jdbcClient
        .sql(
            """
            SELECT series_id, competition_id, competition_name, home_team, away_team,
                   kickoff_at, last_sequence_number
            FROM matches
            WHERE state <> 'SETTLED'
            ORDER BY scheduled_kickoff, series_id
            LIMIT :limit OFFSET :offset
            """)
        .param("limit", limit)
        .param("offset", offset)
        .query((rs, rowNum) -> mapMatch(rs))
        .list();
  }

  public Optional<MatchRow> findMatchBySeriesId(String seriesId) {
    return jdbcClient
        .sql(
            """
            SELECT series_id, competition_id, competition_name, home_team, away_team,
                   kickoff_at, last_sequence_number
            FROM matches
            WHERE series_id = :seriesId
            """)
        .param("seriesId", seriesId)
        .query((rs, rowNum) -> mapMatch(rs))
        .optional();
  }

  public List<MarketRow> findMarketsBySeriesIds(List<String> seriesIds) {
    if (seriesIds.isEmpty()) {
      return List.of();
    }
    return jdbcClient
        .sql(
            """
            SELECT id, series_id, market_code, name, status, display_order
            FROM markets
            WHERE series_id IN (:seriesIds)
            ORDER BY series_id, display_order, market_code
            """)
        .param("seriesIds", seriesIds)
        .query((rs, rowNum) -> mapMarket(rs))
        .list();
  }

  public List<SelectionRow> findSelectionsBySeriesIds(List<String> seriesIds) {
    if (seriesIds.isEmpty()) {
      return List.of();
    }
    return jdbcClient
        .sql(
            """
            SELECT s.id, s.market_id, s.selection_code, s.status, s.odds_value, s.odds_version,
                   s.valid_until, s.display_order
            FROM selections s
            JOIN markets m ON m.id = s.market_id
            WHERE m.series_id IN (:seriesIds)
            ORDER BY m.series_id, m.display_order, m.market_code, s.display_order,
                     s.selection_code
            """)
        .param("seriesIds", seriesIds)
        .query((rs, rowNum) -> mapSelection(rs))
        .list();
  }

  public List<ResultRow> findResultsBySeriesIds(List<String> seriesIds) {
    if (seriesIds.isEmpty()) {
      return List.of();
    }
    return jdbcClient
        .sql(
            """
            SELECT r.selection_id, r.result, r.partial, r.recorded_at, r.sequence_number
            FROM selection_results r
            JOIN selections s ON s.id = r.selection_id
            JOIN markets m ON m.id = s.market_id
            WHERE m.series_id IN (:seriesIds)
            """)
        .param("seriesIds", seriesIds)
        .query((rs, rowNum) -> mapResult(rs))
        .list();
  }

  private static MatchRow mapMatch(ResultSet rs) throws SQLException {
    return new MatchRow(
        rs.getString("series_id"),
        rs.getString("competition_id"),
        rs.getString("competition_name"),
        rs.getString("home_team"),
        rs.getString("away_team"),
        JdbcTimes.instant(rs, "kickoff_at"),
        rs.getLong("last_sequence_number"));
  }

  private static MarketRow mapMarket(ResultSet rs) throws SQLException {
    return new MarketRow(
        UUID.fromString(rs.getString("id")),
        rs.getString("series_id"),
        rs.getString("market_code"),
        rs.getString("name"),
        MarketStatus.valueOf(rs.getString("status")),
        rs.getInt("display_order"));
  }

  private static SelectionRow mapSelection(ResultSet rs) throws SQLException {
    return new SelectionRow(
        UUID.fromString(rs.getString("id")),
        UUID.fromString(rs.getString("market_id")),
        rs.getString("selection_code"),
        MarketStatus.valueOf(rs.getString("status")),
        rs.getBigDecimal("odds_value"),
        rs.getLong("odds_version"),
        JdbcTimes.instant(rs, "valid_until"),
        rs.getInt("display_order"));
  }

  private static ResultRow mapResult(ResultSet rs) throws SQLException {
    return new ResultRow(
        UUID.fromString(rs.getString("selection_id")),
        SelectionResultValue.valueOf(rs.getString("result")),
        rs.getBoolean("partial"),
        JdbcTimes.instant(rs, "recorded_at"),
        rs.getLong("sequence_number"));
  }

  public record MatchRow(
      String seriesId,
      String competitionId,
      String competitionName,
      String homeTeam,
      String awayTeam,
      Instant kickoffAt,
      long lastSequenceNumber) {}

  public record MarketRow(
      UUID id,
      String seriesId,
      String marketCode,
      String name,
      MarketStatus status,
      int displayOrder) {}

  public record SelectionRow(
      UUID id,
      UUID marketId,
      String selectionCode,
      MarketStatus status,
      BigDecimal oddsValue,
      long oddsVersion,
      Instant validUntil,
      int displayOrder) {}

  public record ResultRow(
      UUID selectionId,
      SelectionResultValue result,
      boolean partial,
      Instant recordedAt,
      long sequenceNumber) {}
}
