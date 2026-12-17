package com.gnovoab.virtualsports.football.engine.match.persistence;

import com.gnovoab.virtualsports.football.engine.match.MarketStatus;
import com.gnovoab.virtualsports.football.engine.shared.JdbcTimes;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Persistence for market selections and their odds/status state. */
@Repository
public class SelectionRepository {

  private final JdbcClient jdbcClient;

  public SelectionRepository(JdbcClient jdbcClient) {
    this.jdbcClient = jdbcClient;
  }

  public List<StoredSelection> findByMarketIdOrdered(UUID marketId) {
    return jdbcClient
        .sql(
            """
            SELECT id, market_id, selection_code, status, odds_value, odds_version,
                   valid_until, display_order
            FROM selections
            WHERE market_id = CAST(:marketId AS uuid)
            ORDER BY display_order, selection_code
            """)
        .param("marketId", marketId.toString())
        .query((rs, rowNum) -> map(rs))
        .list();
  }

  public void insert(
      UUID id,
      UUID marketId,
      String selectionCode,
      MarketStatus status,
      BigDecimal oddsValue,
      long oddsVersion,
      Instant validUntil,
      int displayOrder,
      Instant now) {
    jdbcClient
        .sql(
            """
            INSERT INTO selections (
                id, market_id, selection_code, status, odds_value, odds_version, valid_until,
                display_order, created_at, updated_at
            ) VALUES (
                CAST(:id AS uuid), CAST(:marketId AS uuid), :selectionCode, :status, :oddsValue,
                :oddsVersion, :validUntil, :displayOrder, :now, :now
            )
            """)
        .param("id", id.toString())
        .param("marketId", marketId.toString())
        .param("selectionCode", selectionCode)
        .param("status", status.name())
        .param("oddsValue", oddsValue)
        .param("oddsVersion", oddsVersion)
        .param("validUntil", JdbcTimes.toDb(validUntil))
        .param("displayOrder", displayOrder)
        .param("now", JdbcTimes.toDb(now))
        .update();
  }

  public void updateOdds(
      UUID selectionId,
      BigDecimal oddsValue,
      long oddsVersion,
      Instant validUntil,
      MarketStatus status,
      Instant now) {
    jdbcClient
        .sql(
            """
            UPDATE selections
            SET odds_value = :oddsValue, odds_version = :oddsVersion,
                valid_until = :validUntil, status = :status, updated_at = :now
            WHERE id = CAST(:id AS uuid)
            """)
        .param("oddsValue", oddsValue)
        .param("oddsVersion", oddsVersion)
        .param("validUntil", JdbcTimes.toDb(validUntil))
        .param("status", status.name())
        .param("now", JdbcTimes.toDb(now))
        .param("id", selectionId.toString())
        .update();
  }

  public void closeByMarketId(UUID marketId, Instant now) {
    jdbcClient
        .sql(
            """
            UPDATE selections
            SET status = 'CLOSED', updated_at = :now
            WHERE market_id = CAST(:marketId AS uuid)
            """)
        .param("now", JdbcTimes.toDb(now))
        .param("marketId", marketId.toString())
        .update();
  }

  private static StoredSelection map(ResultSet rs) throws SQLException {
    return new StoredSelection(
        UUID.fromString(rs.getString("id")),
        UUID.fromString(rs.getString("market_id")),
        rs.getString("selection_code"),
        MarketStatus.valueOf(rs.getString("status")),
        rs.getBigDecimal("odds_value"),
        rs.getLong("odds_version"),
        JdbcTimes.instant(rs, "valid_until"),
        rs.getInt("display_order"));
  }

  public record StoredSelection(
      UUID id,
      UUID marketId,
      String selectionCode,
      MarketStatus status,
      BigDecimal oddsValue,
      long oddsVersion,
      Instant validUntil,
      int displayOrder) {}
}
