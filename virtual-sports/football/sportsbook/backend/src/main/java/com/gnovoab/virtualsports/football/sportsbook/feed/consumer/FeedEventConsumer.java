package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

import com.gnovoab.virtualsports.football.sportsbook.feed.FeedIngestionService;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedRecordContext;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedTraceHeaders;
import com.gnovoab.virtualsports.football.sportsbook.feed.SequenceGapException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Kafka feed listener with manual acknowledgment strictly AFTER the DB transaction commits. Zero
 * HTTP and zero Kafka producer usage occurs in the poll/apply path. Poison is handled inside
 * ingestion (quarantine + buffered + ack); transient errors propagate so the container
 * retries/pauses with bounded backoff and never skips the offset.
 */
@Component
public class FeedEventConsumer {

  private final FeedIngestionService ingestionService;
  private final JsonMapper jsonMapper;
  private final FeedGapCoordinator gapCoordinator;

  public FeedEventConsumer(
      FeedIngestionService ingestionService,
      JsonMapper jsonMapper,
      FeedGapCoordinator gapCoordinator) {
    this.ingestionService = ingestionService;
    this.jsonMapper = jsonMapper;
    this.gapCoordinator = gapCoordinator;
  }

  @KafkaListener(
      id = "football-feed-consumer",
      topics = "${football.feed.topic:vs.soccer.match-events.v1}",
      containerFactory = "feedKafkaListenerContainerFactory",
      autoStartup = "${football.feed.consumer-auto-startup:true}")
  public void onRecord(ConsumerRecord<String, String> record, Acknowledgment acknowledgment) {
    FeedRecordContext context = toContext(record);
    try {
      putMdc(context);
      ingestionService.ingest(context);
      acknowledgment.acknowledge();
    } catch (SequenceGapException gap) {
      // Record gap, pause this partition and leave the gap offset uncommitted (no ack).
      gapCoordinator.recordGap(context, gap);
    } finally {
      MDC.remove("traceId");
      MDC.remove("spanId");
      MDC.remove("correlationId");
    }
  }

  FeedRecordContext toContext(ConsumerRecord<String, String> record) {
    Map<String, String> headers = new ConcurrentHashMap<>();
    record
        .headers()
        .forEach(header -> {
          if (header.value() != null) {
            headers.put(header.key(), new String(header.value(), StandardCharsets.UTF_8));
          }
        });
    FeedTraceHeaders trace =
        FeedTraceHeaders.fromHeaders(
            headers.get(FeedTraceHeaders.TRACEPARENT),
            headers.get(FeedTraceHeaders.TRACESTATE),
            headers.get(FeedTraceHeaders.CORRELATION_ID));
    byte[] payload =
        record.value() == null ? new byte[0] : record.value().getBytes(StandardCharsets.UTF_8);
    return new FeedRecordContext(
        record.topic(),
        record.partition(),
        record.offset(),
        record.key(),
        payload,
        trace.toJson(jsonMapper),
        trace.traceParent(),
        trace.traceState(),
        trace.correlationId());
  }

  private static void putMdc(FeedRecordContext context) {
    if (context.traceParent() != null) {
      String[] parts = context.traceParent().split("-");
      if (parts.length >= 3) {
        MDC.put("traceId", parts[1]);
        MDC.put("spanId", parts[2]);
      }
    }
    if (context.correlationId() != null) {
      MDC.put("correlationId", context.correlationId());
    }
  }
}
