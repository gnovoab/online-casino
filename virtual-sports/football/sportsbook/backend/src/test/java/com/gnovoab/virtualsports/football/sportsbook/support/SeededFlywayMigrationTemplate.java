package com.gnovoab.virtualsports.football.sportsbook.support;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;

/**
 * Reusable seeded Flyway migration test template for the Sportsbook schema (WI-FB-005 prevention,
 * board #145). One scenario cleans the database, migrates to a base version, seeds legacy rows,
 * migrates to a target version and verifies the migrated schema. Future additive migrations reuse
 * this template by supplying their base/target versions and seed/verification hooks, keeping the
 * Flyway/container plumbing out of each migration test.
 */
public final class SeededFlywayMigrationTemplate {

  @FunctionalInterface
  public interface SqlStep {
    void run(Connection connection) throws SQLException;
  }

  private final String jdbcUrl;
  private final String username;
  private final String password;

  public SeededFlywayMigrationTemplate(String jdbcUrl, String username, String password) {
    this.jdbcUrl = jdbcUrl;
    this.username = username;
    this.password = password;
  }

  /**
   * Clean -> migrate to {@code baseVersion} -> seed legacy rows -> migrate to {@code targetVersion}
   * -> verify. The database starts empty for every call.
   */
  public void runSeededScenario(
      String baseVersion, String targetVersion, SqlStep seed, SqlStep verify) throws SQLException {
    clean();
    migrateTo(baseVersion);
    try (Connection connection = connect()) {
      seed.run(connection);
    }
    migrateTo(targetVersion);
    try (Connection connection = connect()) {
      verify.run(connection);
    }
  }

  public void clean() {
    Flyway.configure().dataSource(jdbcUrl, username, password).cleanDisabled(false).load().clean();
  }

  public void migrateTo(String version) {
    Flyway.configure().dataSource(jdbcUrl, username, password).target(version).load().migrate();
  }

  public Connection connect() throws SQLException {
    return DriverManager.getConnection(jdbcUrl, username, password);
  }

  public static int queryInt(Connection connection, String sql) throws SQLException {
    return (int) queryLong(connection, sql);
  }

  public static long queryLong(Connection connection, String sql) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet resultSet = statement.executeQuery(sql)) {
      if (!resultSet.next()) {
        throw new SQLException("query returned no rows: " + sql);
      }
      return resultSet.getLong(1);
    }
  }

  public static String queryString(Connection connection, String sql) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet resultSet = statement.executeQuery(sql)) {
      if (!resultSet.next()) {
        throw new SQLException("query returned no rows: " + sql);
      }
      String value = resultSet.getString(1);
      if (value == null) {
        throw new SQLException("query returned NULL: " + sql);
      }
      return value;
    }
  }
}
