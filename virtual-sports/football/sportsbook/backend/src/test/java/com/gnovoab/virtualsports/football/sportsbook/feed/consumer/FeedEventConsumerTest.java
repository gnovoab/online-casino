package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.gnovoab.virtualsports.football.sportsbook.feed.FeedIngestionService;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedRecordContext;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.Acknowledgment;
import tools.jackson.databind.json.JsonMapper;

@SuppressWarnings("NullAway")
class FeedEventConsumerTest {

  private final FeedIngestionService ingestion = mock(FeedIngestionService.class);
  private final Acknowledgment ack = mock(Acknowledgment.class);
  private final FeedGapCoordinator gapCoordinator = mock(FeedGapCoordinator.class);
  private final FeedEventConsumer consumer =
      new FeedEventConsumer(ingestion, JsonMapper.builder().build(), gapCoordinator);

  private ConsumerRecord<String, String> record(
      String key, @org.jspecify.annotations.Nullable String value, RecordHeaders headers) {
    return new ConsumerRecord<>(
        "vs.soccer.match-events.v1",
        1,
        42L,
        -1L,
        TimestampType.NO_TIMESTAMP_TYPE,
        -1,
        -1,
        key,
        value,
        headers,
        Optional.empty());
  }

  @Test
  void buildsContextWithValidatedTraceHeadersAndAcknowledgesAfterIngest() {
    RecordHeaders headers = new RecordHeaders();
    headers.add(
        "traceparent",
        "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01".getBytes(StandardCharsets.UTF_8));
    headers.add("tracestate", "gnovoab=x".getBytes(StandardCharsets.UTF_8));
    headers.add("x-correlation-id", "corr-1".getBytes(StandardCharsets.UTF_8));
    headers.add(
        "authorization", "Bearer should-not-be-propagated".getBytes(StandardCharsets.UTF_8));
    headers.add("empty", null);
    ConsumerRecord<String, String> record = record("vf-1", "{\"a\":1}", headers);
    FeedRecordContext context = consumer.toContext(record);
    assertThat(context.topic()).isEqualTo("vs.soccer.match-events.v1");
    assertThat(context.partition()).isEqualTo(1);
    assertThat(context.offset()).isEqualTo(42L);
    assertThat(context.key()).isEqualTo("vf-1");
    assertThat(context.traceParent()).startsWith("00-4bf92f");
    assertThat(context.traceState()).isEqualTo("gnovoab=x");
    assertThat(context.correlationId()).isEqualTo("corr-1");
    assertThat(context.headersJson()).contains("traceparent").doesNotContain("authorization");
    consumer.onRecord(record, ack);
    verify(ingestion).ingest(any(FeedRecordContext.class));
    verify(ack).acknowledge();
  }

  @Test
  void populatesMdcDuringIngestionAndClearsAfterward() {
    RecordHeaders headers = new RecordHeaders();
    headers.add(
        "traceparent",
        "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01".getBytes(StandardCharsets.UTF_8));
    headers.add("x-correlation-id", "corr-mdc".getBytes(StandardCharsets.UTF_8));
    String[] observed = new String[3];
    doAnswer(
            invocation -> {
              observed[0] = org.slf4j.MDC.get("traceId");
              observed[1] = org.slf4j.MDC.get("spanId");
              observed[2] = org.slf4j.MDC.get("correlationId");
              return null;
            })
        .when(ingestion)
        .ingest(any());
    consumer.onRecord(record("vf-1", "{}", headers), ack);
    assertThat(observed[0]).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
    assertThat(observed[1]).isEqualTo("00f067aa0ba902b7");
    assertThat(observed[2]).isEqualTo("corr-mdc");
    assertThat(org.slf4j.MDC.get("traceId")).isNull();
    assertThat(org.slf4j.MDC.get("correlationId")).isNull();
  }

  @Test
  void nullValueAndMissingHeadersAreHandled() {
    FeedRecordContext context = consumer.toContext(record("vf-1", null, new RecordHeaders()));
    assertThat(context.payload()).isEmpty();
    assertThat(context.traceParent()).isNull();
    assertThat(context.headersJson()).isEqualTo("{}");
  }

  @Test
  void doesNotAcknowledgeWhenIngestionThrowsTransientError() {
    doThrow(new IllegalStateException("db down")).when(ingestion).ingest(any());
    ConsumerRecord<String, String> record = record("vf-1", "{}", new RecordHeaders());
    assertThatThrownBy(() -> consumer.onRecord(record, ack))
        .isInstanceOf(IllegalStateException.class);
    verify(ack, never()).acknowledge();
  }

  @Test
  void contextDefensivelyCopiesPayload() {
    byte[] payload = {1, 2, 3};
    FeedRecordContext ctx = new FeedRecordContext("t", 0, 0L, "k", payload, "{}", null, null, null);
    payload[0] = 9;
    assertThat(ctx.payload()[0]).isEqualTo((byte) 1);
    FeedRecordContext nullPayload =
        new FeedRecordContext("t", 0, 0L, "k", null, "{}", null, null, null);
    assertThat(nullPayload.payload()).isEmpty();
    assertThat(ctx.payload()).hasSize(3);
  }

  @Test
  void exceptionsCarryClassification() {
    com.gnovoab.virtualsports.football.sportsbook.feed.SequenceGapException ex =
        new com.gnovoab.virtualsports.football.sportsbook.feed.SequenceGapException("s", 2, 4);
    assertThat(ex.getMessage()).contains("expected 2");
    assertThat(ex.seriesId()).isEqualTo("s");
    assertThat(ex.expectedSequence()).isEqualTo(2);
    assertThat(ex.actualSequence()).isEqualTo(4);
  }

  @Test
  @DisplayName("sequence gap records the original offset, pauses the partition and never acks")
  void sequenceGapRecordsGapPausesPartitionAndNeverAcknowledges() {
    com.gnovoab.virtualsports.football.sportsbook.feed.SequenceGapException gap =
        new com.gnovoab.virtualsports.football.sportsbook.feed.SequenceGapException("vf-1", 3, 4);
    doThrow(gap).when(ingestion).ingest(any());
    ConsumerRecord<String, String> record = record("vf-1", "{}", new RecordHeaders());
    consumer.onRecord(record, ack);
    verify(ack, never()).acknowledge();
    org.mockito.ArgumentCaptor<FeedRecordContext> captor =
        org.mockito.ArgumentCaptor.forClass(FeedRecordContext.class);
    verify(gapCoordinator).recordGap(captor.capture(), org.mockito.ArgumentMatchers.eq(gap));
    FeedRecordContext recorded = captor.getValue();
    assertThat(recorded.topic()).isEqualTo("vs.soccer.match-events.v1");
    assertThat(recorded.partition()).isEqualTo(1);
    assertThat(recorded.offset()).isEqualTo(42L);
    assertThat(recorded.key()).isEqualTo("vf-1");
  }
}
