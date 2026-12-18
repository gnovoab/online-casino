package com.gnovoab.virtualsports.football.engine.outbox.persistence;

import static com.gnovoab.virtualsports.football.engine.testsupport.JdbcMocks.invokeMapper;
import static com.gnovoab.virtualsports.football.engine.testsupport.JdbcMocks.jdbcClient;
import static com.gnovoab.virtualsports.football.engine.testsupport.JdbcMocks.statementSpec;
import static com.gnovoab.virtualsports.football.engine.testsupport.JdbcMocks.stubRowMapperQuery;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.engine.outbox.LeaseLostException;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxEvent;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxEventType;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxHeaders;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import tools.jackson.databind.json.JsonMapper;

@DisplayName(
    "OutboxEventRepository — fenced allocation/insert, mapping, and publication bookkeeping")
class OutboxEventRepositoryTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");
  private static final String SERIES = "vf-20261217-010";
  private static final UUID TOKEN = UUID.randomUUID();
  private static final UUID MESSAGE_ID = UUID.randomUUID();
  private static final OutboxHeaders HEADERS =
      new OutboxHeaders("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", null, "corr-1");

  private static OutboxEvent event() {
    return new OutboxEvent(
        5L,
        "vs.soccer.match-events.v1",
        SERIES,
        SERIES,
        OutboxEventType.FIXTURE,
        1,
        1L,
        MESSAGE_ID,
        "{}",
        HEADERS,
        NOW,
        null,
        0);
  }

  private static OffsetDateTime db(Instant instant) {
    return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  @Test
  @DisplayName("allocateSequence increments under the lease fence and throws when zero rows update")
  void allocateSequence() {
    StatementSpec statement = statementSpec();
    JdbcClient.MappedQuerySpec<Long> longSpec = mock(JdbcClient.MappedQuerySpec.class);
    when(statement.query(Long.class)).thenReturn(longSpec);
    when(statement.update()).thenReturn(1);
    when(longSpec.single()).thenReturn(7L);
    OutboxEventRepository repository =
        new OutboxEventRepository(jdbcClient(statement), JsonMapper.builder().build());

    assertThat(repository.allocateSequence(SERIES, TOKEN, NOW)).isEqualTo(7L);

    StatementSpec stale = statementSpec();
    when(stale.update()).thenReturn(0);
    OutboxEventRepository staleRepository =
        new OutboxEventRepository(jdbcClient(stale), JsonMapper.builder().build());
    assertThatThrownBy(() -> staleRepository.allocateSequence(SERIES, TOKEN, NOW))
        .isInstanceOf(LeaseLostException.class);
  }

  @Test
  @DisplayName("insertGuarded inserts with serialized headers and throws when the lease is stale")
  void insertGuarded() {
    StatementSpec statement = statementSpec();
    when(statement.update()).thenReturn(1, 0);
    OutboxEventRepository repository =
        new OutboxEventRepository(jdbcClient(statement), JsonMapper.builder().build());

    repository.insertGuarded(event(), TOKEN, NOW);

    ArgumentCaptor<String> headers = ArgumentCaptor.forClass(String.class);
    verify(statement).param(org.mockito.ArgumentMatchers.eq("headers"), headers.capture());
    assertThat(headers.getValue()).contains("traceparent").contains("x-correlation-id");
    assertThatThrownBy(() -> repository.insertGuarded(event(), TOKEN, NOW))
        .isInstanceOf(LeaseLostException.class);
  }

  @Test
  @DisplayName("findUnpublished orders pending rows and parses persisted headers/payload")
  void findUnpublished() throws Exception {
    StatementSpec statement = statementSpec();
    ArgumentCaptor<RowMapper<OutboxEvent>> captor = stubRowMapperQuery(statement, List.of(event()));
    JdbcClient jdbc = jdbcClient(statement);
    OutboxEventRepository repository =
        new OutboxEventRepository(jdbc, JsonMapper.builder().build());

    List<OutboxEvent> events = repository.findUnpublished(100);

    assertThat(events).containsExactly(event());
    verify(statement).param("limit", 100);
    ResultSet rs = mock(ResultSet.class);
    when(rs.getLong("id")).thenReturn(5L);
    when(rs.getString("topic")).thenReturn("vs.soccer.match-events.v1");
    when(rs.getString("message_key")).thenReturn(SERIES);
    when(rs.getString("series_id")).thenReturn(SERIES);
    when(rs.getString("event_type")).thenReturn("FIXTURE");
    when(rs.getInt("schema_version")).thenReturn(1);
    when(rs.getLong("sequence_number")).thenReturn(1L);
    when(rs.getString("message_id")).thenReturn(MESSAGE_ID.toString());
    when(rs.getString("payload_text")).thenReturn("{}");
    when(rs.getString("headers_text"))
        .thenReturn(
            "{\"traceparent\":\"00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01\",\"x-correlation-id\":\"corr-1\"}");
    when(rs.getObject("created_at", OffsetDateTime.class)).thenReturn(db(NOW));
    when(rs.getObject("published_at", OffsetDateTime.class)).thenReturn(null);
    when(rs.getInt("publish_attempts")).thenReturn(0);
    assertThat(invokeMapper(captor, rs)).isEqualTo(event());

    when(rs.getObject("published_at", OffsetDateTime.class)).thenReturn(db(NOW.plusSeconds(1)));
    when(rs.getInt("publish_attempts")).thenReturn(2);
    OutboxEvent published = invokeMapper(captor, rs);
    assertThat(published.publishedAt()).isEqualTo(NOW.plusSeconds(1));
    assertThat(published.publishAttempts()).isEqualTo(2);
  }

  @Test
  @DisplayName("markPublished and recordFailure update attempt counters with single-row predicates")
  void bookkeeping() {
    StatementSpec statement = statementSpec();
    when(statement.update()).thenReturn(1, 0);
    OutboxEventRepository repository =
        new OutboxEventRepository(jdbcClient(statement), JsonMapper.builder().build());

    assertThat(repository.markPublished(5L, NOW)).isTrue();
    assertThat(repository.markPublished(5L, NOW)).isFalse();
    repository.recordFailure(6L);
    verify(statement, org.mockito.Mockito.atLeast(2))
        .param(org.mockito.ArgumentMatchers.eq("now"), org.mockito.ArgumentMatchers.any());
    verify(statement).param("id", 6L);
    org.mockito.Mockito.verify(statement, org.mockito.Mockito.times(3))
        .param(org.mockito.ArgumentMatchers.eq("id"), org.mockito.ArgumentMatchers.anyLong());
  }
}
