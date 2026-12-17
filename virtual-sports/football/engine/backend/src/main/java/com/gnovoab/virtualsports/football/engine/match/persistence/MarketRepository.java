package com.gnovoab.virtualsports.football.engine.match.persistence;

import com.gnovoab.virtualsports.football.engine.match.MarketStatus;
import com.gnovoab.virtualsports.football.engine.shared.JdbcTimes;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Persistence for match markets. */
@Repository
public class MarketRepository {

  private final JdbcClient jdbcClient;

  public MarketRepository(JdbcClient jdbcClient) {
    this.jdbcClient = jdbcClient;
  }

  public Optional<StoredMarket> findBySeriesId(String seriesId) {
    return jdbcClient
        .sql(
            """
            SELECT id, series_id, market_code, name, status, display_order
            FROM markets
            WHERE series_id = :seriesId
            ORDER BY display_order, market_code
            LIMIT 1
            """)
        .param("seriesId", seriesId)
        .query((rs, rowNum) -> map(rs))
        .optional();
  }

  public void insert(
      UUID id,
      String seriesId,
      String marketCode,
      String name,
      MarketStatus status,
      int displayOrder,
      Instant now) {
    jdbcClient
        .sql(
            """
            INSERT INTO markets (
                id, series_id, market_code, name, status, display_order, created_at, updated_at
            ) VALUES (
                CAST(:id AS uuid), :seriesId, :marketCode, :name, :status, :displayOrder,
                :now, :now
            )
            """)
        .param("id", id.toString())
        .param("seriesId", seriesId)
        .param("marketCode", marketCode)
        .param("name", name)
        .param("status", status.name())
        .param("displayOrder", displayOrder)
        .param("now", JdbcTimes.toDb(now))
        .update();
  }

  public void updateStatus(UUID marketId, MarketStatus status, Instant now) {
    jdbcClient
        .sql("UPDATE markets SET status = :status, updated_at = :now WHERE id = CAST(:id AS uuid)")
        .param("status", status.name())
        .param("now", JdbcTimes.toDb(now))
        .param("id", marketId.toString())
        .update();
  }

  private static StoredMarket map(ResultSet rs) throws SQLException {
    return new StoredMarket(
        UUID.fromString(rs.getString("id")),
        rs.getString("series_id"),
        rs.getString("market_code"),
        rs.getString("name"),
        MarketStatus.valueOf(rs.getString("status")),
        rs.getInt("display_order"));
  }

  public record StoredMarket(
      UUID id,
      String seriesId,
      String marketCode,
      String name,
      MarketStatus status,
      int displayOrder) {}
}
