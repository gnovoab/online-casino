package com.gnovoab.virtualsports.football.sportsbook.quarantine;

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

/** Ordered per-seriesId quarantine buffer + durable DLQ trigger outbox (idempotent inserts). */
@Repository
public class QuarantineBufferRepository {

  static final String COLUMNS =
      "id, topic, partition, kafka_offset, series_id, message_id, sequence_number,"
          + " schema_version, payload, headers::text AS headers, error_code,"
          + " is_quarantine_trigger, dlq_published_at, received_at, applied_at, replayed_at,"
          + " replay_outcome";

  private final JdbcClient jdbc;

  public QuarantineBufferRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Idempotent on UNIQUE(topic, partition, kafka_offset); returns true when a row was inserted. */
  public boolean insertIfAbsent(
      String topic,
      int partition,
      long kafkaOffset,
      String seriesId,
      @Nullable UUID messageId,
      @Nullable Long sequenceNumber,
      @Nullable Integer schemaVersion,
      byte[] payload,
      String headersJson,
      @Nullable String errorCode,
      boolean quarantineTrigger,
      Instant receivedAt) {
    int inserted =
        jdbc.sql(
                "INSERT INTO quarantine_buffer (topic, partition, kafka_offset, series_id,"
                    + " message_id, sequence_number, schema_version, payload, headers,"
                    + " error_code, is_quarantine_trigger, received_at) VALUES (:topic,"
                    + " :partition, :kafkaOffset, :seriesId, :messageId, :sequenceNumber,"
                    + " :schemaVersion, :payload, CAST(:headers AS jsonb), :errorCode,"
                    + " :trigger, :receivedAt) ON CONFLICT (topic, partition, kafka_offset)"
                    + " DO NOTHING")
            .param("topic", topic)
            .param("partition", partition)
            .param("kafkaOffset", kafkaOffset)
            .param("seriesId", seriesId)
            .param("messageId", messageId)
            .param("sequenceNumber", sequenceNumber)
            .param("schemaVersion", schemaVersion)
            .param("payload", payload)
            .param("headers", headersJson)
            .param("errorCode", errorCode)
            .param("trigger", quarantineTrigger)
            .param("receivedAt", Timestamp.from(receivedAt))
            .update();
    return inserted == 1;
  }

  public Optional<QuarantineBufferRow> findByCoordinates(
      String topic, int partition, long kafkaOffset) {
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM quarantine_buffer WHERE topic = :topic AND partition = :partition"
                + " AND kafka_offset = :kafkaOffset")
        .param("topic", topic)
        .param("partition", partition)
        .param("kafkaOffset", kafkaOffset)
        .query(QuarantineBufferRepository::map)
        .optional();
  }

  public List<QuarantineBufferRow> findPendingDlqTriggers(int limit) {
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM quarantine_buffer WHERE is_quarantine_trigger = true"
                + " AND dlq_published_at IS NULL ORDER BY id ASC LIMIT :limit")
        .param("limit", limit)
        .query(QuarantineBufferRepository::map)
        .list();
  }

  public List<QuarantineBufferRow> findUnappliedForSeriesOrdered(String seriesId) {
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM quarantine_buffer WHERE series_id = :seriesId AND applied_at IS NULL"
                + " ORDER BY partition ASC, kafka_offset ASC")
        .param("seriesId", seriesId)
        .query(QuarantineBufferRepository::map)
        .list();
  }

  public long countUnappliedForSeries(String seriesId) {
    Long count =
        jdbc.sql(
                "SELECT count(*) FROM quarantine_buffer WHERE series_id = :seriesId"
                    + " AND applied_at IS NULL")
            .param("seriesId", seriesId)
            .query(Long.class)
            .single();
    return count == null ? 0L : count;
  }

  public boolean markDlqPublished(long id, Instant now) {
    return jdbc.sql(
                "UPDATE quarantine_buffer SET dlq_published_at = :now WHERE id = :id"
                    + " AND is_quarantine_trigger = true AND dlq_published_at IS NULL")
            .param("now", Timestamp.from(now))
            .param("id", id)
            .update()
        == 1;
  }

  public boolean markApplied(long id, Instant now, String outcome) {
    return jdbc.sql(
                "UPDATE quarantine_buffer SET applied_at = :now, replayed_at = :now,"
                    + " replay_outcome = :outcome WHERE id = :id AND applied_at IS NULL")
            .param("now", Timestamp.from(now))
            .param("outcome", outcome)
            .param("id", id)
            .update()
        == 1;
  }

  public boolean markReplayFailed(long id, Instant now) {
    return jdbc.sql(
                "UPDATE quarantine_buffer SET replayed_at = :now, replay_outcome = 'FAILED'"
                    + " WHERE id = :id AND applied_at IS NULL")
            .param("now", Timestamp.from(now))
            .param("id", id)
            .update()
        == 1;
  }

  public void clearDlqPublishedForSeriesTriggers(String seriesId) {
    jdbc.sql(
            "UPDATE quarantine_buffer SET dlq_published_at = NULL WHERE series_id = :seriesId"
                + " AND is_quarantine_trigger = true")
        .param("seriesId", seriesId)
        .update();
  }

  public long countAllRows() {
    Long count = jdbc.sql("SELECT count(*) FROM quarantine_buffer").query(Long.class).single();
    return count == null ? 0L : count;
  }

  public long countPendingDlqTriggers() {
    Long count =
        jdbc.sql(
                "SELECT count(*) FROM quarantine_buffer WHERE is_quarantine_trigger = true"
                    + " AND dlq_published_at IS NULL")
            .query(Long.class)
            .single();
    return count == null ? 0L : count;
  }

  static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp value = rs.getTimestamp(column);
    return value == null ? null : value.toInstant();
  }

  static QuarantineBufferRow map(ResultSet rs, int rowNum) throws SQLException {
    long sequenceNumber = rs.getLong("sequence_number");
    Long seq = rs.wasNull() ? null : sequenceNumber;
    int schemaVersion = rs.getInt("schema_version");
    Integer schema = rs.wasNull() ? null : schemaVersion;
    return new QuarantineBufferRow(
        rs.getLong("id"),
        rs.getString("topic"),
        rs.getInt("partition"),
        rs.getLong("kafka_offset"),
        rs.getString("series_id"),
        rs.getObject("message_id", UUID.class),
        seq,
        schema,
        rs.getBytes("payload"),
        rs.getString("headers"),
        rs.getString("error_code"),
        rs.getBoolean("is_quarantine_trigger"),
        instant(rs, "dlq_published_at"),
        rs.getTimestamp("received_at").toInstant(),
        instant(rs, "applied_at"),
        instant(rs, "replayed_at"),
        rs.getString("replay_outcome"));
  }
}
