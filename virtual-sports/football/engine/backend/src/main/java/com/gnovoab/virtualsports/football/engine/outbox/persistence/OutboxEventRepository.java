package com.gnovoab.virtualsports.football.engine.outbox.persistence;

import com.gnovoab.virtualsports.football.engine.outbox.LeaseLostException;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxEvent;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxEventType;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxHeaders;
import com.gnovoab.virtualsports.football.engine.shared.JdbcTimes;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Persistence for outbox_events and the guarded per-series sequence allocation. */
@Repository
public class OutboxEventRepository {

  private final JdbcClient jdbcClient;
  private final JsonMapper jsonMapper;

  public OutboxEventRepository(JdbcClient jdbcClient, JsonMapper jsonMapper) {
    this.jdbcClient = jdbcClient;
    this.jsonMapper = jsonMapper;
  }

  /**
   * Allocates the next per-series sequence number only while the writer's lease token is valid
   * ({@code lease_token = token AND lease_expires_at > now}); otherwise writes zero rows and throws
   * {@link LeaseLostException}.
   */
  public long allocateSequence(String seriesId, UUID leaseToken, Instant now) {
    int updated =
        jdbcClient
            .sql(
                """
                UPDATE matches
                SET last_sequence_number = last_sequence_number + 1
                WHERE series_id = :seriesId
                  AND lease_token = CAST(:leaseToken AS uuid)
                  AND lease_expires_at > :now
                """)
            .param("seriesId", seriesId)
            .param("leaseToken", leaseToken.toString())
            .param("now", JdbcTimes.toDb(now))
            .update();
    if (updated != 1) {
      throw new LeaseLostException("Match lease lost before sequence allocation");
    }
    return jdbcClient
        .sql("SELECT last_sequence_number FROM matches WHERE series_id = :seriesId")
        .param("seriesId", seriesId)
        .query(Long.class)
        .single();
  }

  /**
   * Inserts the outbox row only when the lease token is still valid; a stale writer inserts zero
   * rows (no event) and rolls back.
   */
  public void insertGuarded(OutboxEvent event, UUID leaseToken, Instant now) {
    int inserted =
        jdbcClient
            .sql(
                """
                INSERT INTO outbox_events (
                    topic, message_key, series_id, event_type, schema_version, sequence_number,
                    message_id, payload, headers, created_at
                )
                SELECT
                    :topic, :messageKey, :seriesId, :eventType, :schemaVersion, :sequenceNumber,
                    CAST(:messageId AS uuid), CAST(:payload AS jsonb), CAST(:headers AS jsonb),
                    :createdAt
                WHERE EXISTS (
                    SELECT 1 FROM matches
                    WHERE series_id = :seriesId
                      AND lease_token = CAST(:leaseToken AS uuid)
                      AND lease_expires_at > :now
                )
                """)
            .param("topic", event.topic())
            .param("messageKey", event.messageKey())
            .param("seriesId", event.seriesId())
            .param("eventType", event.eventType().name())
            .param("schemaVersion", event.schemaVersion())
            .param("sequenceNumber", event.sequenceNumber())
            .param("messageId", event.messageId().toString())
            .param("payload", event.payloadJson())
            .param("headers", jsonMapper.writeValueAsString(event.headers().toMap()))
            .param("createdAt", JdbcTimes.toDb(event.createdAt()))
            .param("leaseToken", leaseToken.toString())
            .param("now", JdbcTimes.toDb(now))
            .update();
    if (inserted != 1) {
      throw new LeaseLostException("Match lease lost before outbox append");
    }
  }

  public List<OutboxEvent> findUnpublished(int limit) {
    return jdbcClient
        .sql(
            """
            SELECT id, topic, message_key, series_id, event_type, schema_version,
                   sequence_number, message_id, payload::text AS payload_text,
                   headers::text AS headers_text, created_at, published_at, publish_attempts
            FROM outbox_events
            WHERE published_at IS NULL
            ORDER BY id
            LIMIT :limit
            """)
        .param("limit", limit)
        .query((rs, rowNum) ->
            new OutboxEvent(
                rs.getLong("id"),
                rs.getString("topic"),
                rs.getString("message_key"),
                rs.getString("series_id"),
                OutboxEventType.valueOf(rs.getString("event_type")),
                rs.getInt("schema_version"),
                rs.getLong("sequence_number"),
                UUID.fromString(rs.getString("message_id")),
                rs.getString("payload_text"),
                parseHeaders(rs.getString("headers_text")),
                JdbcTimes.instant(rs, "created_at"),
                JdbcTimes.nullableInstant(rs, "published_at"),
                rs.getInt("publish_attempts")))
        .list();
  }

  public boolean markPublished(long id, Instant now) {
    int updated =
        jdbcClient
            .sql(
                """
                UPDATE outbox_events
                SET published_at = :now, publish_attempts = publish_attempts + 1
                WHERE id = :id AND published_at IS NULL
                """)
            .param("now", JdbcTimes.toDb(now))
            .param("id", id)
            .update();
    return updated == 1;
  }

  public void recordFailure(long id) {
    jdbcClient
        .sql(
            """
            UPDATE outbox_events
            SET publish_attempts = publish_attempts + 1
            WHERE id = :id AND published_at IS NULL
            """)
        .param("id", id)
        .update();
  }

  private OutboxHeaders parseHeaders(String headersJson) {
    JsonNode node = jsonMapper.readTree(headersJson);
    Map<String, String> values = new LinkedHashMap<>();
    node.properties().forEach(entry -> values.put(entry.getKey(), entry.getValue().stringValue()));
    return OutboxHeaders.fromMap(values);
  }
}
