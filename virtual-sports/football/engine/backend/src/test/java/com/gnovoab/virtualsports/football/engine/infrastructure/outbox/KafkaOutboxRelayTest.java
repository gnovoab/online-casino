package com.gnovoab.virtualsports.football.engine.infrastructure.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.engine.outbox.OutboxEvent;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxEventType;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxHeaders;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxPublicationService;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxRelayProperties;
import com.gnovoab.virtualsports.football.engine.outbox.RelayResult;
import com.gnovoab.virtualsports.football.engine.outbox.persistence.OutboxEventRepository;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

@DisplayName("KafkaOutboxRelay — leader-lock SQL errors, interrupt and release-failure paths")
class KafkaOutboxRelayTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");

  private static OutboxRelayProperties properties() {
    return new OutboxRelayProperties(false, 100, 10000, 1000, 30000);
  }

  @SuppressWarnings("unchecked")
  private static KafkaTemplate<String, String> template() {
    return mock(KafkaTemplate.class);
  }

  @Test
  @DisplayName("connection SQLException is wrapped as leader-lock failure")
  void connectionSqlFailureIsWrapped() throws Exception {
    DataSource dataSource = mock(DataSource.class);
    when(dataSource.getConnection()).thenThrow(new SQLException("db down"));
    KafkaOutboxRelay relay =
        new KafkaOutboxRelay(
            dataSource,
            mock(OutboxEventRepository.class),
            mock(OutboxPublicationService.class),
            template(),
            properties(),
            Clock.fixed(NOW, ZoneOffset.UTC));

    assertThatThrownBy(relay::relayPending)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("leader lock");
  }

  @Test
  @DisplayName("non-leader result and unlock SQL failure are contained without publishing")
  void nonLeaderAndUnlockFailure() throws Exception {
    DataSource dataSource = mock(DataSource.class);
    Connection connection = mock(Connection.class);
    PreparedStatement lockStatement = mock(PreparedStatement.class);
    ResultSet lockResult = mock(ResultSet.class);
    PreparedStatement unlockStatement = mock(PreparedStatement.class);
    when(dataSource.getConnection()).thenReturn(connection);
    when(connection.prepareStatement("SELECT pg_try_advisory_lock(?)")).thenReturn(lockStatement);
    when(lockStatement.executeQuery()).thenReturn(lockResult);
    when(lockResult.next()).thenReturn(false);
    OutboxEventRepository repository = mock(OutboxEventRepository.class);
    KafkaOutboxRelay relay =
        new KafkaOutboxRelay(
            dataSource,
            repository,
            mock(OutboxPublicationService.class),
            template(),
            properties(),
            Clock.fixed(NOW, ZoneOffset.UTC));

    assertThat(relay.relayPending()).isEqualTo(RelayResult.notLeader());

    when(lockResult.next()).thenReturn(true);
    when(lockResult.getBoolean(1)).thenReturn(true);
    when(repository.findUnpublished(100)).thenReturn(List.of());
    when(connection.prepareStatement("SELECT pg_advisory_unlock(?)")).thenReturn(unlockStatement);
    when(unlockStatement.executeQuery()).thenThrow(new SQLException("unlock failed"));

    assertThat(relay.relayPending()).isEqualTo(RelayResult.of(0, 0));
  }

  @Test
  @DisplayName("interrupted broker acknowledgement re-interrupts and records a failed row")
  @SuppressWarnings("unchecked")
  void interruptedAcknowledgementRecordsFailure() throws Exception {
    DataSource dataSource = mock(DataSource.class);
    Connection connection = mock(Connection.class);
    PreparedStatement lockStatement = mock(PreparedStatement.class);
    PreparedStatement unlockStatement = mock(PreparedStatement.class);
    ResultSet lockResult = mock(ResultSet.class);
    when(dataSource.getConnection()).thenReturn(connection);
    when(connection.prepareStatement("SELECT pg_try_advisory_lock(?)")).thenReturn(lockStatement);
    when(connection.prepareStatement("SELECT pg_advisory_unlock(?)")).thenReturn(unlockStatement);
    when(lockStatement.executeQuery()).thenReturn(lockResult);
    when(lockResult.next()).thenReturn(true);
    when(lockResult.getBoolean(1)).thenReturn(true);
    ResultSet unlockResult = mock(ResultSet.class);
    when(unlockStatement.executeQuery()).thenReturn(unlockResult);
    when(unlockResult.next()).thenReturn(true);

    OutboxEvent event =
        new OutboxEvent(
            7L,
            "vs.soccer.match-events.v1",
            "vf-1",
            "vf-1",
            OutboxEventType.FIXTURE,
            1,
            1L,
            UUID.randomUUID(),
            "{}",
            new OutboxHeaders(
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", null, null),
            NOW,
            null,
            0);
    OutboxEventRepository repository = mock(OutboxEventRepository.class);
    when(repository.findUnpublished(100)).thenReturn(List.of(event));
    OutboxPublicationService publicationService = mock(OutboxPublicationService.class);
    CompletableFuture<?> future = mock(CompletableFuture.class);
    when(future.get(anyLong(), any(TimeUnit.class))).thenThrow(new InterruptedException("stop"));
    KafkaTemplate<String, String> kafkaTemplate = template();
    when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn((CompletableFuture) future);
    KafkaOutboxRelay relay =
        new KafkaOutboxRelay(
            dataSource,
            repository,
            publicationService,
            kafkaTemplate,
            properties(),
            Clock.fixed(NOW, ZoneOffset.UTC));

    try {
      assertThat(relay.relayPending()).isEqualTo(RelayResult.of(0, 1));
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
    verify(publicationService).recordFailure(eq(7L));
  }
}
