package com.gnovoab.virtualsports.football.sportsbook.readmodel;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Persistence for local market/selection odds and TTL state. */
@Repository
public class MarketSelectionsRepository {

  static final String COLUMNS =
      "id, series_id, market_id, market_name, selection_code, status, odds_value,"
          + " odds_version, valid_until, last_feed_sequence, created_at, updated_at";

  private final JdbcClient jdbc;

  public MarketSelectionsRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Optional<MarketSelectionRow> findByKey(
      String seriesId, String marketId, String selectionCode) {
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM market_selections WHERE series_id = :seriesId AND market_id = :marketId"
                + " AND selection_code = :selectionCode")
        .param("seriesId", seriesId)
        .param("marketId", marketId)
        .param("selectionCode", selectionCode)
        .query(MarketSelectionsRepository::map)
        .optional();
  }

  public boolean existsMarket(String seriesId, String marketId) {
    return jdbc.sql(
                "SELECT count(*) FROM market_selections WHERE series_id = :seriesId"
                    + " AND market_id = :marketId")
            .param("seriesId", seriesId)
            .param("marketId", marketId)
            .query(Long.class)
            .single()
        > 0;
  }

  public List<MarketSelectionRow> findBySeriesIdOrdered(String seriesId) {
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM market_selections WHERE series_id = :seriesId"
                + " ORDER BY market_id ASC, selection_code ASC")
        .param("seriesId", seriesId)
        .query(MarketSelectionsRepository::map)
        .list();
  }

  public List<MarketSelectionRow> lockBySeriesIdForUpdateOrdered(String seriesId) {
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM market_selections WHERE series_id = :seriesId ORDER BY id ASC FOR UPDATE")
        .param("seriesId", seriesId)
        .query(MarketSelectionsRepository::map)
        .list();
  }

  public Optional<MarketSelectionRow> lockByIdForShare(UUID id) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM market_selections WHERE id = :id FOR SHARE")
        .param("id", id)
        .query(MarketSelectionsRepository::map)
        .optional();
  }

  public void upsert(
      String seriesId,
      String marketId,
      String marketName,
      String selectionCode,
      SelectionStatus status,
      BigDecimal oddsValue,
      long oddsVersion,
      java.time.Instant validUntil,
      long lastFeedSequence,
      java.time.Instant now) {
    jdbc.sql(
            "INSERT INTO market_selections (id, series_id, market_id, market_name,"
                + " selection_code, status, odds_value, odds_version, valid_until,"
                + " last_feed_sequence, created_at, updated_at) VALUES (:id, :seriesId,"
                + " :marketId, :marketName, :selectionCode, :status, :oddsValue, :oddsVersion,"
                + " :validUntil, :lastFeedSequence, :now, :now) ON CONFLICT (series_id, market_id,"
                + " selection_code) DO UPDATE SET market_name = EXCLUDED.market_name,"
                + " status = EXCLUDED.status, odds_value = EXCLUDED.odds_value,"
                + " odds_version = EXCLUDED.odds_version, valid_until = EXCLUDED.valid_until,"
                + " last_feed_sequence = EXCLUDED.last_feed_sequence,"
                + " updated_at = EXCLUDED.updated_at")
        .param("id", UUID.randomUUID())
        .param("seriesId", seriesId)
        .param("marketId", marketId)
        .param("marketName", marketName)
        .param("selectionCode", selectionCode)
        .param("status", status.name())
        .param("oddsValue", oddsValue)
        .param("oddsVersion", oddsVersion)
        .param("validUntil", Timestamp.from(validUntil))
        .param("lastFeedSequence", lastFeedSequence)
        .param("now", Timestamp.from(now))
        .update();
  }

  public void markSuspended(UUID id, long lastFeedSequence, java.time.Instant now) {
    jdbc.sql(
            "UPDATE market_selections SET status = 'SUSPENDED',"
                + " last_feed_sequence = :lastFeedSequence, updated_at = :now WHERE id = :id")
        .param("lastFeedSequence", lastFeedSequence)
        .param("now", Timestamp.from(now))
        .param("id", id)
        .update();
  }

  static MarketSelectionRow map(ResultSet rs, int rowNum) throws SQLException {
    return new MarketSelectionRow(
        rs.getObject("id", UUID.class),
        rs.getString("series_id"),
        rs.getString("market_id"),
        rs.getString("market_name"),
        rs.getString("selection_code"),
        SelectionStatus.valueOf(rs.getString("status")),
        rs.getBigDecimal("odds_value"),
        rs.getLong("odds_version"),
        rs.getTimestamp("valid_until").toInstant(),
        rs.getLong("last_feed_sequence"),
        rs.getTimestamp("created_at").toInstant(),
        rs.getTimestamp("updated_at").toInstant());
  }
}
