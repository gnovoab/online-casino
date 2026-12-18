package com.gnovoab.virtualsports.football.sportsbook.readmodel;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Insert-once append-only persistence for irreversible selection results. */
@Repository
public class SelectionResultsRepository {

  private static final String COLUMNS =
      "selection_id, result, partial, recorded_at, sequence_number, message_id";

  private final JdbcClient jdbc;

  public SelectionResultsRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Optional<SelectionResultRow> findBySelectionId(UUID selectionId) {
    return jdbc.sql(
            "SELECT " + COLUMNS + " FROM selection_results WHERE selection_id = :selectionId")
        .param("selectionId", selectionId)
        .query(SelectionResultsRepository::map)
        .optional();
  }

  public boolean existsBySelectionId(UUID selectionId) {
    return jdbc.sql("SELECT count(*) FROM selection_results WHERE selection_id = :selectionId")
            .param("selectionId", selectionId)
            .query(Long.class)
            .single()
        > 0;
  }

  public List<UUID> findResultSelectionIdsBySeriesId(String seriesId) {
    return jdbc.sql(
            "SELECT r.selection_id FROM selection_results r JOIN market_selections s"
                + " ON s.id = r.selection_id WHERE s.series_id = :seriesId")
        .param("seriesId", seriesId)
        .query(UUID.class)
        .list();
  }

  public boolean insertOnce(SelectionResultRow row) {
    int inserted =
        jdbc.sql(
                "INSERT INTO selection_results (selection_id, result, partial, recorded_at,"
                    + " sequence_number, message_id) VALUES (:selectionId, :result, :partial,"
                    + " :recordedAt, :sequenceNumber, :messageId)"
                    + " ON CONFLICT (selection_id) DO NOTHING")
            .param("selectionId", row.selectionId())
            .param("result", row.result().name())
            .param("partial", row.partial())
            .param("recordedAt", Timestamp.from(row.recordedAt()))
            .param("sequenceNumber", row.sequenceNumber())
            .param("messageId", row.messageId())
            .update();
    return inserted == 1;
  }

  static SelectionResultRow map(ResultSet rs, int rowNum) throws SQLException {
    return new SelectionResultRow(
        rs.getObject("selection_id", UUID.class),
        SelectionResultValue.valueOf(rs.getString("result")),
        rs.getBoolean("partial"),
        rs.getTimestamp("recorded_at").toInstant(),
        rs.getLong("sequence_number"),
        rs.getObject("message_id", UUID.class));
  }
}
