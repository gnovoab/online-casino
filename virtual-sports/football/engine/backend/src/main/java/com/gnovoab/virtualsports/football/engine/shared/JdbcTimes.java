package com.gnovoab.virtualsports.football.engine.shared;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.jspecify.annotations.Nullable;

/** Timestamp binding/reading helpers (stored as PostgreSQL TIMESTAMPTZ in UTC). */
public final class JdbcTimes {

  private JdbcTimes() {}

  public static OffsetDateTime toDb(Instant instant) {
    return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  public static Instant instant(ResultSet resultSet, String column) throws SQLException {
    OffsetDateTime value = resultSet.getObject(column, OffsetDateTime.class);
    if (value == null) {
      throw new SQLException("Expected non-null timestamp column " + column);
    }
    return value.toInstant();
  }

  public static @Nullable Instant nullableInstant(ResultSet resultSet, String column)
      throws SQLException {
    OffsetDateTime value = resultSet.getObject(column, OffsetDateTime.class);
    return value == null ? null : value.toInstant();
  }
}
