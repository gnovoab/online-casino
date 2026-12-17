package com.gnovoab.virtualsports.football.engine.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.engine.config.KafkaTopicConfig;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxAppender.SequenceAllocation;
import com.gnovoab.virtualsports.football.engine.outbox.persistence.OutboxEventRepository;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("OutboxAppender — fenced sequence allocation, deterministic messageId, guarded insert")
class OutboxAppenderTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");
  private static final String SERIES = "vf-20261217-010";
  private static final UUID TOKEN = UUID.randomUUID();
  private static final OutboxHeaders HEADERS =
      new OutboxHeaders("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", null, "corr-1");

  private OutboxEventRepository repository;
  private OutboxAppender appender;

  @BeforeEach
  void setUp() {
    repository = mock(OutboxEventRepository.class);
    appender = new OutboxAppender(repository, JsonMapper.builder().build());
  }

  @Test
  @DisplayName("append allocates sequence 1 for FIXTURE, builds payload, and inserts guarded row")
  void appendsFixture() {
    when(repository.allocateSequence(SERIES, TOKEN, NOW)).thenReturn(1L);

    OutboxEvent event =
        appender.append(
            OutboxEventType.FIXTURE,
            SERIES,
            TOKEN,
            NOW,
            HEADERS,
            (sequence, messageId) ->
                Map.of("sequence", sequence, "messageId", messageId.toString()));

    assertThat(event.sequenceNumber()).isEqualTo(1L);
    assertThat(event.messageId())
        .isEqualTo(MessageIds.forEvent(SERIES, 1L, OutboxEventType.FIXTURE));
    assertThat(event.topic()).isEqualTo(KafkaTopicConfig.MATCH_EVENTS_TOPIC);
    assertThat(event.messageKey()).isEqualTo(SERIES);
    assertThat(event.schemaVersion()).isEqualTo(1);
    assertThat(event.payloadJson())
        .contains("\"sequence\":1")
        .contains(event.messageId().toString());
    assertThat(event.headers()).isEqualTo(HEADERS);
    assertThat(event.createdAt()).isEqualTo(NOW);
    assertThat(event.publishedAt()).isNull();
    verify(repository).insertGuarded(event, TOKEN, NOW);
  }

  @Test
  @DisplayName("append allows ODDS/RESULT with sequence >= 2 and rejects invalid sequences")
  void sequenceValidation() {
    when(repository.allocateSequence(SERIES, TOKEN, NOW)).thenReturn(2L);
    OutboxEvent odds =
        appender.append(
            OutboxEventType.ODDS, SERIES, TOKEN, NOW, HEADERS, (seq, msg) -> Map.of("s", seq));
    assertThat(odds.sequenceNumber()).isEqualTo(2L);

    when(repository.allocateSequence(SERIES, TOKEN, NOW)).thenReturn(2L);
    assertThatThrownBy(() ->
            appender.append(
                OutboxEventType.FIXTURE, SERIES, TOKEN, NOW, HEADERS, (seq, msg) -> Map.of()))
        .isInstanceOf(IllegalStateException.class);

    when(repository.allocateSequence(SERIES, TOKEN, NOW)).thenReturn(1L);
    assertThatThrownBy(() ->
            appender.append(
                OutboxEventType.ODDS, SERIES, TOKEN, NOW, HEADERS, (seq, msg) -> Map.of()))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() ->
            appender.append(
                OutboxEventType.RESULT, SERIES, TOKEN, NOW, HEADERS, (seq, msg) -> Map.of()))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName(
      "allocate returns deterministic allocation and appendAllocated validates payload/seq")
  void allocateAndAppendAllocated() {
    when(repository.allocateSequence(SERIES, TOKEN, NOW)).thenReturn(3L);
    SequenceAllocation allocation = appender.allocate(OutboxEventType.RESULT, SERIES, TOKEN, NOW);

    assertThat(allocation.sequenceNumber()).isEqualTo(3L);
    assertThat(allocation.messageId())
        .isEqualTo(MessageIds.forEvent(SERIES, 3L, OutboxEventType.RESULT));

    OutboxEvent event =
        appender.appendAllocated(
            OutboxEventType.RESULT, SERIES, TOKEN, NOW, HEADERS, allocation, Map.of("ok", true));
    assertThat(event.sequenceNumber()).isEqualTo(3L);
    verify(repository).insertGuarded(event, TOKEN, NOW);

    assertThatThrownBy(() ->
            appender.appendAllocated(
                OutboxEventType.RESULT,
                SERIES,
                TOKEN,
                NOW,
                HEADERS,
                allocation,
                com.gnovoab.virtualsports.football.engine.testsupport.NullValues.nullString()))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() ->
            appender.appendAllocated(
                OutboxEventType.FIXTURE, SERIES, TOKEN, NOW, HEADERS, allocation, Map.of()))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("allocate enforces sequence rules without going through append")
  void allocateValidatesSequence() {
    when(repository.allocateSequence(SERIES, TOKEN, NOW)).thenReturn(2L);
    assertThatThrownBy(() -> appender.allocate(OutboxEventType.FIXTURE, SERIES, TOKEN, NOW))
        .isInstanceOf(IllegalStateException.class);

    when(repository.allocateSequence(SERIES, TOKEN, NOW)).thenReturn(1L);
    assertThatThrownBy(() -> appender.allocate(OutboxEventType.RESULT, SERIES, TOKEN, NOW))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("append propagates lease loss from allocation or guarded insert")
  void propagatesLeaseLoss() {
    when(repository.allocateSequence(SERIES, TOKEN, NOW)).thenThrow(new LeaseLostException("lost"));
    assertThatThrownBy(() ->
            appender.append(
                OutboxEventType.FIXTURE, SERIES, TOKEN, NOW, HEADERS, (seq, msg) -> Map.of()))
        .isInstanceOf(LeaseLostException.class);

    org.mockito.Mockito.reset(repository);
    when(repository.allocateSequence(SERIES, TOKEN, NOW)).thenReturn(1L);
    doThrow(new LeaseLostException("insert lost"))
        .when(repository)
        .insertGuarded(any(), eq(TOKEN), eq(NOW));
    assertThatThrownBy(() ->
            appender.append(
                OutboxEventType.FIXTURE, SERIES, TOKEN, NOW, HEADERS, (seq, msg) -> Map.of()))
        .isInstanceOf(LeaseLostException.class);
  }

  @Test
  @DisplayName("append rejects a null payload factory result")
  void rejectsNullPayload() {
    when(repository.allocateSequence(SERIES, TOKEN, NOW)).thenReturn(1L);
    assertThatThrownBy(() ->
            appender.append(
                OutboxEventType.FIXTURE,
                SERIES,
                TOKEN,
                NOW,
                HEADERS,
                (seq, msg) ->
                    com.gnovoab.virtualsports.football.engine.testsupport.NullValues.nullString()))
        .isInstanceOf(IllegalStateException.class);
  }
}
