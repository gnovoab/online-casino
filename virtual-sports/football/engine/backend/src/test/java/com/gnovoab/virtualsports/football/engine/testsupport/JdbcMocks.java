package com.gnovoab.virtualsports.football.engine.testsupport;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.simple.JdbcClient.MappedQuerySpec;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;

/**
 * Unit-test helpers for repositories backed by {@code JdbcClient}. Suppression justification:
 * captured {@code RowMapper} generics require the single unchecked test-only cast below.
 */
@SuppressWarnings("unchecked")
public final class JdbcMocks {

  private JdbcMocks() {}

  public static JdbcClient jdbcClient(StatementSpec statement) {
    JdbcClient jdbcClient = mock(JdbcClient.class);
    when(jdbcClient.sql(anyString())).thenReturn(statement);
    return jdbcClient;
  }

  public static StatementSpec statementSpec() {
    StatementSpec statement = mock(StatementSpec.class);
    when(statement.param(anyString(), any())).thenReturn(statement);
    return statement;
  }

  public static <T> ArgumentCaptor<RowMapper<T>> stubRowMapperQuery(
      StatementSpec statement, List<T> rows) {
    ArgumentCaptor<RowMapper<T>> captor =
        (ArgumentCaptor<RowMapper<T>>) (ArgumentCaptor<?>) ArgumentCaptor.forClass(RowMapper.class);
    MappedQuerySpec<T> spec = mock(MappedQuerySpec.class);
    when(statement.query(captor.capture())).thenReturn(spec);
    when(spec.list()).thenReturn(rows);
    when(spec.optional()).thenReturn(rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0)));
    when(spec.single()).thenReturn(rows.isEmpty() ? null : rows.get(0));
    return captor;
  }

  public static <T> T invokeMapper(ArgumentCaptor<RowMapper<T>> captor, ResultSet resultSet)
      throws SQLException {
    return captor.getValue().mapRow(resultSet, 0);
  }
}
