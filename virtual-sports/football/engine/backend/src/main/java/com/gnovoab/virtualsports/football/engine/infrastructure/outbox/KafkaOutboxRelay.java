package com.gnovoab.virtualsports.football.engine.infrastructure.outbox;

import com.gnovoab.virtualsports.football.engine.outbox.OutboxEvent;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxPublicationService;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxRelay;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxRelayProperties;
import com.gnovoab.virtualsports.football.engine.outbox.RelayResult;
import com.gnovoab.virtualsports.football.engine.outbox.persistence.OutboxEventRepository;
import com.gnovoab.virtualsports.football.engine.simulation.SeedDerivation;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

/**
 * Single-threaded ordered outbox relay. Only this package ({@code ..infrastructure.outbox..}) may
 * import Kafka producer APIs. A PostgreSQL session advisory lock gives a single-owner relay across
 * replicas; rows are published in {@code id} order, waiting for broker acknowledgement before
 * marking them published. Any failure stops progress without skipping rows.
 */
@Service
public class KafkaOutboxRelay implements OutboxRelay {

  private static final Logger LOG = LoggerFactory.getLogger(KafkaOutboxRelay.class);
  static final long LEADER_LOCK_KEY = SeedDerivation.deriveLong("engine", "outbox-relay", "leader");

  private final DataSource dataSource;
  private final OutboxEventRepository repository;
  private final OutboxPublicationService publicationService;
  private final KafkaTemplate<String, String> kafkaTemplate;
  private final OutboxRelayProperties properties;
  private final Clock clock;

  public KafkaOutboxRelay(
      DataSource dataSource,
      OutboxEventRepository repository,
      OutboxPublicationService publicationService,
      KafkaTemplate<String, String> kafkaTemplate,
      OutboxRelayProperties properties,
      Clock clock) {
    this.dataSource = dataSource;
    this.repository = repository;
    this.publicationService = publicationService;
    this.kafkaTemplate = kafkaTemplate;
    this.properties = properties;
    this.clock = clock;
  }

  @Override
  public RelayResult relayPending() {
    try (Connection connection = dataSource.getConnection()) {
      if (!tryAcquireLeaderLock(connection)) {
        return RelayResult.notLeader();
      }
      try {
        return publishPendingBatch();
      } finally {
        releaseLeaderLock(connection);
      }
    } catch (SQLException ex) {
      throw new IllegalStateException("Outbox relay leader lock failure", ex);
    }
  }

  private RelayResult publishPendingBatch() {
    List<OutboxEvent> events = repository.findUnpublished(properties.batchSize());
    int published = 0;
    for (OutboxEvent event : events) {
      try {
        publish(event);
      } catch (OutboxPublishException ex) {
        publicationService.recordFailure(event.id());
        LOG.warn(
            "Outbox publish stopped; row remains pending id={} eventType={} seriesId={} cause={}",
            event.id(),
            event.eventType(),
            event.seriesId(),
            ex.failureCause());
        return RelayResult.of(published, 1);
      }
      publicationService.markPublished(event.id(), clock.instant());
      published++;
    }
    return RelayResult.of(published, 0);
  }

  private void publish(OutboxEvent event) {
    ProducerRecord<String, String> record =
        new ProducerRecord<>(event.topic(), event.messageKey(), event.payloadJson());
    event
        .headers()
        .toMap()
        .forEach((key, value) -> record.headers().add(key, value.getBytes(StandardCharsets.UTF_8)));
    try {
      kafkaTemplate.send(record).get(properties.ackTimeoutMs(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new OutboxPublishException("Interrupted while waiting for broker acknowledgement", ex);
    } catch (ExecutionException | TimeoutException | RuntimeException ex) {
      throw new OutboxPublishException("Broker did not acknowledge outbox event", ex);
    }
  }

  private static boolean tryAcquireLeaderLock(Connection connection) throws SQLException {
    try (PreparedStatement statement =
        connection.prepareStatement("SELECT pg_try_advisory_lock(?)")) {
      statement.setLong(1, LEADER_LOCK_KEY);
      try (ResultSet resultSet = statement.executeQuery()) {
        return resultSet.next() && resultSet.getBoolean(1);
      }
    }
  }

  private static void releaseLeaderLock(Connection connection) {
    try (PreparedStatement statement =
        connection.prepareStatement("SELECT pg_advisory_unlock(?)")) {
      statement.setLong(1, LEADER_LOCK_KEY);
      try (ResultSet resultSet = statement.executeQuery()) {
        resultSet.next();
      }
    } catch (SQLException ex) {
      LOG.warn("Outbox relay leader lock release failed: {}", ex.getClass().getSimpleName());
    }
  }

  private static final class OutboxPublishException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final String failureCause;

    private OutboxPublishException(String message, Throwable cause) {
      super(message, cause);
      this.failureCause = cause.getClass().getSimpleName();
    }

    private String failureCause() {
      return failureCause;
    }
  }
}
