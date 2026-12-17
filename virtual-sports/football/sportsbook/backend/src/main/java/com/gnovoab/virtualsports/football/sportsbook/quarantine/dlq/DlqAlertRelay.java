package com.gnovoab.virtualsports.football.sportsbook.quarantine.dlq;

import com.gnovoab.virtualsports.football.sportsbook.config.FeedProperties;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedTraceHeaders;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineBufferRepository;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineBufferRow;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineMetrics;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineService;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Durable DLQ alert relay. The ONLY Sportsbook class allowed to import Kafka producer APIs; it runs
 * scheduled outside the consumer poll/ingestion transaction, publishes the exact DlqAlertEvent
 * envelope keyed by seriesId with trace headers, and marks dlq_published_at only after ack.
 */
@Component
@ConditionalOnProperty(
    name = "football.workers.enabled",
    havingValue = "true",
    matchIfMissing = true)
public class DlqAlertRelay {

  public static final int MAX_PAYLOAD_CHARS = 16384;
  private static final Logger LOG = LoggerFactory.getLogger(DlqAlertRelay.class);

  private final QuarantineBufferRepository buffer;

  @SuppressWarnings("rawtypes")
  private final KafkaTemplate kafkaTemplate;

  private final FeedProperties properties;
  private final JsonMapper jsonMapper;
  private final QuarantineMetrics metrics;
  private final Clock clock;

  @SuppressWarnings("rawtypes")
  private final boolean schedulingEnabled;

  public DlqAlertRelay(
      QuarantineBufferRepository buffer,
      KafkaTemplate kafkaTemplate,
      FeedProperties properties,
      JsonMapper jsonMapper,
      QuarantineMetrics metrics,
      Clock clock,
      @Value("${football.workers.scheduling-enabled:true}") boolean schedulingEnabled) {
    this.schedulingEnabled = schedulingEnabled;
    this.buffer = buffer;
    this.kafkaTemplate = kafkaTemplate;
    this.properties = properties;
    this.jsonMapper = jsonMapper;
    this.metrics = metrics;
    this.clock = clock;
  }

  @Scheduled(fixedDelayString = "${football.feed.dlq-relay-poll-interval-ms:1000}")
  public void scheduledRelay() {
    if (!schedulingEnabled) {
      return;
    }
    relayOnce();
  }

  /** Publishes pending trigger rows; returns number published. Failures stay durable for retry. */
  public int relayOnce() {
    List<QuarantineBufferRow> pending =
        buffer.findPendingDlqTriggers(properties.dlqRelayBatchSize());
    int published = 0;
    for (QuarantineBufferRow row : pending) {
      try {
        DlqAlertEventPayload payload = buildPayload(row);
        String json = jsonMapper.writeValueAsString(payload);
        FeedTraceHeaders trace = FeedTraceHeaders.fromJson(row.headersJson(), jsonMapper);
        String traceParent =
            trace.traceParent() != null
                ? trace.traceParent()
                : "00-" + payload.traceId() + "-" + randomHex16() + "-01";
        ProducerRecord<Object, Object> record =
            new ProducerRecord<>(properties.dlqTopic(), payload.seriesId(), json);
        record.headers().add("traceparent", traceParent.getBytes(StandardCharsets.US_ASCII));
        if (trace.traceState() != null) {
          record
              .headers()
              .add("tracestate", trace.traceState().getBytes(StandardCharsets.US_ASCII));
        }
        if (payload.correlationId() != null) {
          record
              .headers()
              .add("x-correlation-id", payload.correlationId().getBytes(StandardCharsets.US_ASCII));
        }
        kafkaTemplate.send(record).get(5, TimeUnit.SECONDS);
        buffer.markDlqPublished(row.id(), clock.instant());
        published++;
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        metrics.recordDlqPublishFailure("BROKER_ERROR");
        return published;
      } catch (Exception ex) {
        metrics.recordDlqPublishFailure("BROKER_ERROR");
        LOG.warn("dlq_publish_failed rowId={}", row.id());
      }
    }
    return published;
  }

  DlqAlertEventPayload buildPayload(QuarantineBufferRow row) {
    FeedTraceHeaders trace = FeedTraceHeaders.fromJson(row.headersJson(), jsonMapper);
    String traceId = traceId(trace.traceParent());
    String rawPayload =
        row.payload() == null ? "" : new String(row.payload(), StandardCharsets.UTF_8);
    boolean truncated = rawPayload.length() > MAX_PAYLOAD_CHARS;
    String boundedPayload;
    if (truncated) {
      int end = MAX_PAYLOAD_CHARS;
      if (Character.isHighSurrogate(rawPayload.charAt(end - 1))) {
        end--;
      }
      boundedPayload = rawPayload.substring(0, end);
    } else {
      boundedPayload = rawPayload;
    }
    String seriesId = row.seriesId();
    String originalKey = QuarantineService.UNATTRIBUTED_SERIES.equals(seriesId) ? null : seriesId;
    String correlationId = trace.correlationId();
    return new DlqAlertEventPayload(
        1,
        row.topic(),
        row.partition(),
        row.kafkaOffset(),
        seriesId,
        originalKey,
        row.messageId(),
        row.sequenceNumber(),
        row.schemaVersion(),
        row.errorCode() == null ? "INVALID_EVENT_SCHEMA" : row.errorCode(),
        traceId,
        correlationId,
        row.receivedAt(),
        boundedPayload,
        truncated);
  }

  private static String traceId(@Nullable String traceParent) {
    if (traceParent != null) {
      String[] parts = traceParent.split("-");
      if (parts.length >= 2 && parts[1].length() == 32) {
        return parts[1];
      }
    }
    return UUID.randomUUID().toString().replace("-", "");
  }

  private static String randomHex16() {
    return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
  }
}
