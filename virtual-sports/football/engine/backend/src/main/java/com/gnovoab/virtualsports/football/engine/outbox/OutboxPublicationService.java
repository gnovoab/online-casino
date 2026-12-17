package com.gnovoab.virtualsports.football.engine.outbox;

import com.gnovoab.virtualsports.football.engine.outbox.persistence.OutboxEventRepository;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Short independent transactions for relay bookkeeping (never wraps Kafka I/O in a transaction; the
 * relay calls these only after the broker acknowledgement or a failed publish).
 */
@Service
public class OutboxPublicationService {

  private final OutboxEventRepository repository;

  public OutboxPublicationService(OutboxEventRepository repository) {
    this.repository = repository;
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public boolean markPublished(long outboxId, Instant now) {
    return repository.markPublished(outboxId, now);
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void recordFailure(long outboxId) {
    repository.recordFailure(outboxId);
  }
}
