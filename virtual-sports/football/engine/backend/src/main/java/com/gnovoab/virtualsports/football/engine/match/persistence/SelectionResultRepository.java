package com.gnovoab.virtualsports.football.engine.match.persistence;

import com.gnovoab.virtualsports.football.engine.match.SelectionResultValue;
import com.gnovoab.virtualsports.football.engine.shared.JdbcTimes;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Insert-once, append-only persistence for selection_results. There is deliberately no update or
 * delete method: a recorded result is irreversible and a second insert changes nothing.
 */
@Repository
public class SelectionResultRepository {

  private final JdbcClient jdbcClient;

  public SelectionResultRepository(JdbcClient jdbcClient) {
    this.jdbcClient = jdbcClient;
  }

  public List<StoredSelectionResult> findBySeriesId(String seriesId) {
    return jdbcClient
        .sql(
            """
            SELECT r.selection_id, r.result, r.partial, r.recorded_at, r.sequence_number,
                   r.message_id
            FROM selection_results r
            JOIN selections s ON s.id = r.selection_id
            JOIN markets m ON m.id = s.market_id
            WHERE m.series_id = :seriesId
            ORDER BY r.selection_id
            """)
        .param("seriesId", seriesId)
        .query((rs, rowNum) ->
            new StoredSelectionResult(
                UUID.fromString(rs.getString("selection_id")),
                SelectionResultValue.valueOf(rs.getString("result")),
                rs.getBoolean("partial"),
                JdbcTimes.instant(rs, "recorded_at"),
                rs.getLong("sequence_number"),
                UUID.fromString(rs.getString("message_id"))))
        .list();
  }

  /** Returns true when the result row was inserted; false when a result already existed. */
  public boolean insertOnce(
      UUID selectionId,
      SelectionResultValue result,
      boolean partial,
      Instant recordedAt,
      long sequenceNumber,
      UUID messageId) {
    return jdbcClient
            .sql(
                """
                INSERT INTO selection_results (
                    selection_id, result, partial, recorded_at, sequence_number, message_id
                ) VALUES (
                    CAST(:selectionId AS uuid), :result, :partial, :recordedAt, :sequenceNumber,
                    CAST(:messageId AS uuid)
                )
                ON CONFLICT DO NOTHING
                """)
            .param("selectionId", selectionId.toString())
            .param("result", result.name())
            .param("partial", partial)
            .param("recordedAt", JdbcTimes.toDb(recordedAt))
            .param("sequenceNumber", sequenceNumber)
            .param("messageId", messageId.toString())
            .update()
        == 1;
  }

  public record StoredSelectionResult(
      UUID selectionId,
      SelectionResultValue result,
      boolean partial,
      Instant recordedAt,
      long sequenceNumber,
      UUID messageId) {}
}
