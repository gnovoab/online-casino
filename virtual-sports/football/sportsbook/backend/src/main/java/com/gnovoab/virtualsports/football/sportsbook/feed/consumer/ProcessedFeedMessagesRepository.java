package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Append-only messageId dedup markers for successfully applied feed events. */
@Repository
public class ProcessedFeedMessagesRepository {

  private final JdbcClient jdbc;

  public ProcessedFeedMessagesRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public boolean exists(UUID messageId) {
    Long count =
        jdbc.sql("SELECT count(*) FROM processed_feed_messages WHERE message_id = :messageId")
            .param("messageId", messageId)
            .query(Long.class)
            .single();
    return count != null && count > 0;
  }

  public boolean insertIfAbsent(
      UUID messageId,
      String seriesId,
      @Nullable Long sequenceNumber,
      @Nullable Integer partition,
      @Nullable Long kafkaOffset,
      Instant now) {
    int inserted =
        jdbc.sql(
                "INSERT INTO processed_feed_messages (message_id, series_id, sequence_number,"
                    + " partition, kafka_offset, processed_at) VALUES (:messageId, :seriesId,"
                    + " :sequenceNumber, :partition, :kafkaOffset, :now)"
                    + " ON CONFLICT (message_id) DO NOTHING")
            .param("messageId", messageId)
            .param("seriesId", seriesId)
            .param("sequenceNumber", sequenceNumber)
            .param("partition", partition)
            .param("kafkaOffset", kafkaOffset)
            .param("now", Timestamp.from(now))
            .update();
    return inserted == 1;
  }
}
