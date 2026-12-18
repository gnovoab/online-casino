package com.gnovoab.virtualsports.football.engine.outbox;

import com.gnovoab.virtualsports.football.engine.config.KafkaTopicConfig;
import com.gnovoab.virtualsports.football.engine.outbox.persistence.OutboxEventRepository;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Appends an outbox row inside the caller's existing transaction. Sequence allocation and insert
 * are fenced by the caller's match lease token; stale writers write zero rows and raise {@link
 * LeaseLostException} so the whole transaction rolls back.
 */
@Service
public class OutboxAppender {

  private final OutboxEventRepository repository;
  private final JsonMapper jsonMapper;

  public OutboxAppender(OutboxEventRepository repository, JsonMapper jsonMapper) {
    this.repository = repository;
    this.jsonMapper = jsonMapper;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public OutboxEvent append(
      OutboxEventType eventType,
      String seriesId,
      UUID leaseToken,
      Instant now,
      OutboxHeaders headers,
      OutboxPayloadFactory payloadFactory) {
    SequenceAllocation allocation = allocate(eventType, seriesId, leaseToken, now);
    Object payload = payloadFactory.build(allocation.sequenceNumber(), allocation.messageId());
    return appendAllocated(eventType, seriesId, leaseToken, now, headers, allocation, payload);
  }

  /**
   * Allocates the next per-series sequence number and deterministic messageId under the match lease
   * fence. Used when the caller needs the sequence/messageId before building the payload (for
   * example RESULT, whose selection_results rows record the sequence number).
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public SequenceAllocation allocate(
      OutboxEventType eventType, String seriesId, UUID leaseToken, Instant now) {
    long sequenceNumber = repository.allocateSequence(seriesId, leaseToken, now);
    validateSequence(eventType, sequenceNumber);
    return new SequenceAllocation(
        sequenceNumber, MessageIds.forEvent(seriesId, sequenceNumber, eventType));
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public OutboxEvent appendAllocated(
      OutboxEventType eventType,
      String seriesId,
      UUID leaseToken,
      Instant now,
      OutboxHeaders headers,
      SequenceAllocation allocation,
      Object payload) {
    validateSequence(eventType, allocation.sequenceNumber());
    if (payload == null) {
      throw new IllegalStateException("Outbox payload must not be null");
    }
    String payloadJson = jsonMapper.writeValueAsString(payload);
    OutboxEvent event =
        new OutboxEvent(
            0L,
            KafkaTopicConfig.MATCH_EVENTS_TOPIC,
            seriesId,
            seriesId,
            eventType,
            1,
            allocation.sequenceNumber(),
            allocation.messageId(),
            payloadJson,
            headers,
            now,
            null,
            0);
    repository.insertGuarded(event, leaseToken, now);
    return event;
  }

  private static void validateSequence(OutboxEventType eventType, long sequenceNumber) {
    if (eventType == OutboxEventType.FIXTURE && sequenceNumber != 1) {
      throw new IllegalStateException("FIXTURE must be the first event (sequenceNumber 1)");
    }
    if (eventType != OutboxEventType.FIXTURE && sequenceNumber < 2) {
      throw new IllegalStateException(eventType + " requires sequenceNumber at least 2");
    }
  }

  public record SequenceAllocation(long sequenceNumber, UUID messageId) {}
}
