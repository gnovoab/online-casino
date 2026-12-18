package com.gnovoab.virtualsports.football.sportsbook.quarantine.dlq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.config.FeedProperties;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineBufferRepository;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineBufferRow;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineMetrics;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineService;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.json.JsonMapper;

@SuppressWarnings("NullAway")
class DlqAlertRelayTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
  private final QuarantineBufferRepository buffer = mock(QuarantineBufferRepository.class);

  @SuppressWarnings("rawtypes")
  private final KafkaTemplate kafkaTemplate = mock(KafkaTemplate.class);

  private final FeedProperties properties =
      new FeedProperties(
          "vs.soccer.match-events.v1",
          "vs.soccer.sportsbook.dlq.v1",
          true,
          50,
          1000,
          1000,
          10,
          Duration.ofSeconds(60),
          URI.create("http://localhost:8081"),
          false,
          "");
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final QuarantineMetrics metrics = new QuarantineMetrics(registry, buffer);
  private final DlqAlertRelay relay =
      new DlqAlertRelay(buffer, kafkaTemplate, properties, JSON, metrics, clock, true);

  private QuarantineBufferRow row(long id, String seriesId, String errorCode, String payload) {
    return new QuarantineBufferRow(
        id,
        "vs.soccer.match-events.v1",
        2,
        1042L,
        seriesId,
        UUID.fromString("7c9e6679-7425-40de-944b-e07fc1f90ae7"),
        3L,
        1,
        payload.getBytes(StandardCharsets.UTF_8),
        "{\"traceparent\":\"00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01\",\"tracestate\":\"gnovoab=engine\",\"x-correlation-id\":\"corr-1\"}",
        errorCode,
        true,
        null,
        clock.instant(),
        null,
        null,
        null);
  }

  @SuppressWarnings("unchecked")
  @Test
  void publishesExactEnvelopeKeyedBySeriesIdAndMarksPublished() throws Exception {
    when(buffer.findPendingDlqTriggers(50))
        .thenReturn(List.of(row(1, "vf-20261217-001", "UNKNOWN_SELECTION", "{\"bad\":true}")));
    when(kafkaTemplate.send(any(ProducerRecord.class)))
        .thenReturn(CompletableFuture.completedFuture(null));
    assertThat(relay.relayOnce()).isEqualTo(1);
    ArgumentCaptor<ProducerRecord<Object, Object>> captor =
        ArgumentCaptor.forClass(ProducerRecord.class);
    verify(kafkaTemplate).send(captor.capture());
    ProducerRecord<Object, Object> sent = captor.getValue();
    assertThat(sent.topic()).isEqualTo("vs.soccer.sportsbook.dlq.v1");
    assertThat(sent.key()).isEqualTo("vf-20261217-001");
    assertThat(sent.headers().lastHeader("traceparent")).isNotNull();
    assertThat(new String(sent.headers().lastHeader("traceparent").value(), StandardCharsets.UTF_8))
        .startsWith("00-4bf92f");
    assertThat(new String(sent.headers().lastHeader("tracestate").value(), StandardCharsets.UTF_8))
        .isEqualTo("gnovoab=engine");
    assertThat(
            new String(
                sent.headers().lastHeader("x-correlation-id").value(), StandardCharsets.UTF_8))
        .isEqualTo("corr-1");
    var payload = JSON.readTree((String) sent.value());
    assertThat(payload.get("alertSchemaVersion").asInt()).isEqualTo(1);
    assertThat(payload.get("originalTopic").asString()).isEqualTo("vs.soccer.match-events.v1");
    assertThat(payload.get("partition").asInt()).isEqualTo(2);
    assertThat(payload.get("offset").asLong()).isEqualTo(1042L);
    assertThat(payload.get("seriesId").asString()).isEqualTo("vf-20261217-001");
    assertThat(payload.get("originalKey").asString()).isEqualTo("vf-20261217-001");
    assertThat(payload.get("messageId").asString())
        .isEqualTo("7c9e6679-7425-40de-944b-e07fc1f90ae7");
    assertThat(payload.get("sequenceNumber").asLong()).isEqualTo(3L);
    assertThat(payload.get("schemaVersion").asInt()).isEqualTo(1);
    assertThat(payload.get("errorCode").asString()).isEqualTo("UNKNOWN_SELECTION");
    assertThat(payload.get("traceId").asString()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
    assertThat(payload.get("correlationId").asString()).isEqualTo("corr-1");
    assertThat(payload.get("quarantinedAt").asString()).isNotBlank();
    assertThat(payload.get("originalPayload").asString()).isEqualTo("{\"bad\":true}");
    assertThat(payload.get("originalPayloadTruncated").asBoolean()).isFalse();
    verify(buffer).markDlqPublished(1L, clock.instant());
  }

  @Test
  void unattributedPayloadUsesNullMetadataAndGeneratedTraceWithOmittedHeader() throws Exception {
    QuarantineBufferRow unattributed =
        new QuarantineBufferRow(
            2,
            "vs.soccer.match-events.v1",
            1,
            9L,
            QuarantineService.UNATTRIBUTED_SERIES,
            null,
            null,
            null,
            "not-json".getBytes(StandardCharsets.UTF_8),
            "{}",
            null,
            true,
            null,
            clock.instant(),
            null,
            null,
            null);
    DlqAlertEventPayload payload = relay.buildPayload(unattributed);
    assertThat(payload.seriesId()).isEqualTo(QuarantineService.UNATTRIBUTED_SERIES);
    assertThat(payload.originalKey()).isNull();
    assertThat(payload.messageId()).isNull();
    assertThat(payload.sequenceNumber()).isNull();
    assertThat(payload.schemaVersion()).isNull();
    assertThat(payload.errorCode()).isEqualTo("INVALID_EVENT_SCHEMA");
    assertThat(payload.traceId()).hasSize(32);
    assertThat(payload.correlationId()).isNull();
    assertThat(payload.originalPayloadTruncated()).isFalse();
    String json = JSON.writeValueAsString(payload);
    assertThat(json).contains("\"messageId\":null").contains("\"sequenceNumber\":null");
  }

  @Test
  void scheduledRelayIsNoOpWhenSchedulingDisabled() {
    DlqAlertRelay disabled =
        new DlqAlertRelay(buffer, kafkaTemplate, properties, JSON, metrics, clock, false);
    disabled.scheduledRelay();
    verify(buffer, org.mockito.Mockito.never()).findPendingDlqTriggers(50);
  }

  @Test
  void truncatesOversizedPayloadWithoutSplittingSurrogate() {
    String longPayload = "a".repeat(DlqAlertRelay.MAX_PAYLOAD_CHARS - 1) + "\uD83D\uDE00";
    QuarantineBufferRow row = row(3, "vf-1", "INVALID_JSON", longPayload);
    DlqAlertEventPayload payload = relay.buildPayload(row);
    assertThat(payload.originalPayloadTruncated()).isTrue();
    assertThat(payload.originalPayload().length()).isEqualTo(DlqAlertRelay.MAX_PAYLOAD_CHARS - 1);
    QuarantineBufferRow exact = row(4, "vf-1", null, "b".repeat(DlqAlertRelay.MAX_PAYLOAD_CHARS));
    DlqAlertEventPayload exactPayload = relay.buildPayload(exact);
    assertThat(exactPayload.originalPayloadTruncated()).isFalse();
  }

  @SuppressWarnings("unchecked")
  @Test
  void failureLeavesRowPendingAndRecordsBoundedMetric() {
    when(buffer.findPendingDlqTriggers(50))
        .thenReturn(
            List.of(row(1, "vf-1", "INVALID_JSON", "{}"), row(2, "vf-2", "INVALID_JSON", "{}")));
    when(kafkaTemplate.send(any(ProducerRecord.class)))
        .thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")));
    int published = relay.relayOnce();
    assertThat(published).isZero();
    verify(buffer, org.mockito.Mockito.never()).markDlqPublished(any(Long.class), any());
    assertThat(
            registry
                .get("vs.dlq.publish.failures")
                .tag("outcome", "BROKER_ERROR")
                .counter()
                .count())
        .isEqualTo(2.0);
  }

  @SuppressWarnings("unchecked")
  @Test
  void partialFailureContinuesToNextRowAndMarksOnlySuccessfulRowPublished() {
    when(buffer.findPendingDlqTriggers(50))
        .thenReturn(
            List.of(row(1, "vf-1", "INVALID_JSON", "{}"), row(2, "vf-2", "INVALID_JSON", "{}")));
    when(kafkaTemplate.send(any(ProducerRecord.class)))
        .thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")))
        .thenReturn(CompletableFuture.completedFuture(null));
    int published = relay.relayOnce();
    assertThat(published).isEqualTo(1);
    verify(buffer, org.mockito.Mockito.never())
        .markDlqPublished(org.mockito.ArgumentMatchers.eq(1L), any());
    verify(buffer).markDlqPublished(2L, clock.instant());
    assertThat(
            registry
                .get("vs.dlq.publish.failures")
                .tag("outcome", "BROKER_ERROR")
                .counter()
                .count())
        .isEqualTo(1.0);
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  @Test
  void interruptedSendRestoresFlagAndStops() throws Exception {
    when(buffer.findPendingDlqTriggers(50))
        .thenReturn(List.of(row(1, "vf-1", "INVALID_JSON", "{}")));
    CompletableFuture future = mock(CompletableFuture.class);
    when(future.get(5, java.util.concurrent.TimeUnit.SECONDS))
        .thenThrow(new InterruptedException("stop"));
    when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(future);
    assertThat(relay.relayOnce()).isZero();
    assertThat(Thread.interrupted()).isTrue();
  }

  @SuppressWarnings("unchecked")
  @Test
  void relayHandlesMissingTraceHeadersAndMalformedTraceParent() throws Exception {
    QuarantineBufferRow noHeaders =
        new QuarantineBufferRow(
            5,
            "vs.soccer.match-events.v1",
            0,
            1L,
            "vf-1",
            null,
            1L,
            1,
            "{}".getBytes(StandardCharsets.UTF_8),
            "{}",
            null,
            false,
            null,
            clock.instant(),
            null,
            null,
            null);
    when(buffer.findPendingDlqTriggers(50)).thenReturn(List.of(noHeaders));
    when(kafkaTemplate.send(any(ProducerRecord.class)))
        .thenReturn(CompletableFuture.completedFuture(null));
    assertThat(relay.relayOnce()).isEqualTo(1);
    ArgumentCaptor<ProducerRecord<Object, Object>> captor =
        ArgumentCaptor.forClass(ProducerRecord.class);
    verify(kafkaTemplate).send(captor.capture());
    String traceparent =
        new String(
            captor.getValue().headers().lastHeader("traceparent").value(), StandardCharsets.UTF_8);
    assertThat(traceparent).startsWith("00-").endsWith("-01");
    assertThat(captor.getValue().headers().lastHeader("tracestate")).isNull();
    assertThat(captor.getValue().headers().lastHeader("x-correlation-id")).isNull();

    DlqAlertEventPayload noTrace = relay.buildPayload(noHeaders);
    assertThat(noTrace.traceId()).hasSize(32);
    QuarantineBufferRow shortTrace =
        new QuarantineBufferRow(
            6,
            "vs.soccer.match-events.v1",
            0,
            2L,
            "vf-1",
            null,
            null,
            null,
            null,
            "{\"traceparent\":\"00-short-x\"}",
            null,
            false,
            null,
            clock.instant(),
            null,
            null,
            null);
    DlqAlertEventPayload malformed = relay.buildPayload(shortTrace);
    assertThat(malformed.traceId()).hasSize(32).isNotEqualTo("short");
    assertThat(malformed.originalPayload()).isEmpty();
    QuarantineBufferRow malformedHeader =
        new QuarantineBufferRow(
            7,
            "vs.soccer.match-events.v1",
            0,
            3L,
            "vf-1",
            null,
            null,
            null,
            "x".getBytes(StandardCharsets.UTF_8),
            "{\"traceparent\":\"garbage\",\"traceState\":\"x\"}",
            null,
            false,
            null,
            clock.instant(),
            null,
            null,
            null);
    assertThat(relay.buildPayload(malformedHeader).traceId()).hasSize(32);
  }

  @Test
  void truncationWithoutSurrogateAndScheduledRelayRunsWhenEnabled() {
    QuarantineBufferRow longPayload =
        row(8, "vf-1", "INVALID_JSON", "b".repeat(DlqAlertRelay.MAX_PAYLOAD_CHARS + 5));
    DlqAlertEventPayload payload = relay.buildPayload(longPayload);
    assertThat(payload.originalPayloadTruncated()).isTrue();
    assertThat(payload.originalPayload().length()).isEqualTo(DlqAlertRelay.MAX_PAYLOAD_CHARS);
    when(buffer.findPendingDlqTriggers(50)).thenReturn(List.of());
    relay.scheduledRelay();
    verify(buffer).findPendingDlqTriggers(50);
  }
}
