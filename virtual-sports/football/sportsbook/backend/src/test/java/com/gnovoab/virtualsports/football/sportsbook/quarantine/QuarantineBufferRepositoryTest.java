package com.gnovoab.virtualsports.football.sportsbook.quarantine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.simple.JdbcClient.MappedQuerySpec;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;

@DisplayName("QuarantineBufferRepository SQL mapping and update results")
@SuppressWarnings({"NullAway", "unchecked"})
class QuarantineBufferRepositoryTest {

  @Test
  @DisplayName("insertIfAbsent returns true only when one row is inserted")
  void insertIfAbsent() {
    StatementSpec statement = mock(StatementSpec.class);
    when(statement.param(anyString(), any())).thenReturn(statement);
    JdbcClient jdbc = mock(JdbcClient.class);
    when(jdbc.sql(anyString())).thenReturn(statement);
    QuarantineBufferRepository repo = new QuarantineBufferRepository(jdbc);

    when(statement.update()).thenReturn(1);
    assertThat(
            repo.insertIfAbsent(
                "topic",
                0,
                1L,
                "series",
                UUID.randomUUID(),
                2L,
                1,
                new byte[] {1},
                "{}",
                "INVALID_JSON",
                true,
                Instant.parse("2026-12-17T12:00:00Z")))
        .isTrue();
    when(statement.update()).thenReturn(0);
    assertThat(
            repo.insertIfAbsent(
                "topic",
                0,
                1L,
                "series",
                null,
                null,
                null,
                new byte[0],
                "{}",
                null,
                false,
                Instant.EPOCH))
        .isFalse();
  }

  @Test
  @DisplayName("count and update methods handle null counts and zero rows")
  void countsAndUpdates() {
    StatementSpec statement = mock(StatementSpec.class);
    when(statement.param(anyString(), any())).thenReturn(statement);
    MappedQuerySpec<Long> longSpec = mock(MappedQuerySpec.class);
    when(statement.query(Long.class)).thenReturn(longSpec);
    when(longSpec.single()).thenReturn(null);
    JdbcClient jdbc = mock(JdbcClient.class);
    when(jdbc.sql(anyString())).thenReturn(statement);
    QuarantineBufferRepository repo = new QuarantineBufferRepository(jdbc);

    assertThat(repo.countUnappliedForSeries("s")).isZero();
    assertThat(repo.countAllRows()).isZero();
    assertThat(repo.countPendingDlqTriggers()).isZero();
    when(longSpec.single()).thenReturn(3L);
    assertThat(repo.countUnappliedForSeries("s")).isEqualTo(3L);
    assertThat(repo.countAllRows()).isEqualTo(3L);
    assertThat(repo.countPendingDlqTriggers()).isEqualTo(3L);

    when(statement.update()).thenReturn(1, 0, 1, 0, 1, 0, 1);
    Instant now = Instant.parse("2026-12-17T12:00:00Z");
    assertThat(repo.markDlqPublished(1L, now)).isTrue();
    assertThat(repo.markDlqPublished(1L, now)).isFalse();
    assertThat(repo.markApplied(1L, now, "APPLIED")).isTrue();
    assertThat(repo.markApplied(1L, now, "APPLIED")).isFalse();
    assertThat(repo.markReplayFailed(1L, now)).isTrue();
    assertThat(repo.markReplayFailed(1L, now)).isFalse();
    assertThat(repo.clearDlqPublishedForTrigger(1L)).isTrue();
  }

  @Test
  @DisplayName("pending/list queries return mapped rows and map handles nullable columns")
  void queriesAndMapper() throws Exception {
    StatementSpec statement = mock(StatementSpec.class);
    when(statement.param(anyString(), any())).thenReturn(statement);
    ArgumentCaptor<RowMapper<QuarantineBufferRow>> captor =
        (ArgumentCaptor<RowMapper<QuarantineBufferRow>>)
            (ArgumentCaptor<?>) ArgumentCaptor.forClass(RowMapper.class);
    MappedQuerySpec<QuarantineBufferRow> spec = mock(MappedQuerySpec.class);
    when(statement.query(captor.capture())).thenReturn(spec);
    QuarantineBufferRow row = sampleRow();
    when(spec.list()).thenReturn(List.of(row));
    when(spec.optional()).thenReturn(Optional.of(row));
    JdbcClient jdbc = mock(JdbcClient.class);
    when(jdbc.sql(anyString())).thenReturn(statement);
    QuarantineBufferRepository repo = new QuarantineBufferRepository(jdbc);

    assertThat(repo.findByCoordinates("t", 0, 1L)).contains(row);
    assertThat(repo.findPendingDlqTriggers(5)).containsExactly(row);
    assertThat(repo.findUnappliedForSeriesOrdered("s")).containsExactly(row);

    ResultSet rs = mock(ResultSet.class);
    when(rs.getLong("id")).thenReturn(9L);
    when(rs.getString("topic")).thenReturn("t");
    when(rs.getInt("partition")).thenReturn(0);
    when(rs.getLong("kafka_offset")).thenReturn(1L);
    when(rs.getString("series_id")).thenReturn("s");
    when(rs.getObject("message_id", UUID.class)).thenReturn(null);
    when(rs.getLong("sequence_number")).thenReturn(0L);
    when(rs.getInt("schema_version")).thenReturn(0);
    when(rs.getBytes("payload")).thenReturn(new byte[] {1});
    when(rs.getString("headers")).thenReturn("{}");
    when(rs.getString("error_code")).thenReturn(null);
    when(rs.getBoolean("is_quarantine_trigger")).thenReturn(false);
    when(rs.getTimestamp("dlq_published_at")).thenReturn(null);
    when(rs.getTimestamp("received_at")).thenReturn(Timestamp.from(Instant.EPOCH));
    when(rs.getTimestamp("applied_at")).thenReturn(Timestamp.from(Instant.EPOCH));
    when(rs.getTimestamp("replayed_at")).thenReturn(null);
    when(rs.getString("replay_outcome")).thenReturn(null);
    org.mockito.Mockito.when(rs.wasNull()).thenReturn(true);
    assertThat(captor.getValue().mapRow(rs, 0).sequenceNumber()).isNull();
    assertThat(captor.getValue().mapRow(rs, 0).schemaVersion()).isNull();
    assertThat(QuarantineBufferRepository.instant(rs, "dlq_published_at")).isNull();
  }

  private static QuarantineBufferRow sampleRow() {
    return new QuarantineBufferRow(
        1L,
        "t",
        0,
        1L,
        "series",
        null,
        null,
        null,
        new byte[] {1},
        "{}",
        null,
        true,
        null,
        Instant.EPOCH,
        null,
        null,
        null);
  }
}
