package com.gnovoab.virtualsports.football.engine.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("JdbcTimes — timestamp binding and null handling")
class JdbcTimesTest {

  @Test
  @DisplayName("toDb converts to UTC and instant/nullableInstant read or reject nulls")
  void convertsAndReadsTimestamps() throws Exception {
    Instant instant = Instant.parse("2026-12-17T12:00:00Z");
    assertThat(JdbcTimes.toDb(instant))
        .isEqualTo(OffsetDateTime.ofInstant(instant, ZoneOffset.UTC));

    ResultSet resultSet = mock(ResultSet.class);
    when(resultSet.getObject("kickoff_at", OffsetDateTime.class))
        .thenReturn(OffsetDateTime.ofInstant(instant, ZoneOffset.UTC), (OffsetDateTime) null);
    assertThat(JdbcTimes.instant(resultSet, "kickoff_at")).isEqualTo(instant);
    assertThat(JdbcTimes.nullableInstant(resultSet, "kickoff_at")).isNull();
    assertThatThrownBy(() -> JdbcTimes.instant(resultSet, "kickoff_at"))
        .isInstanceOf(SQLException.class);
  }
}
