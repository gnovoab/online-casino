package com.gnovoab.virtualsports.football.sportsbook;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {"spring.flyway.user=test", "spring.flyway.password=test"})
@Testcontainers
@DisplayName("Sportsbook Smoke — Context, Flyway Migration & Per-Connection lock_timeout")
class SmokeIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private DataSource dataSource;

  @Test
  @DisplayName("Spring context loads and Flyway V1 sportsbook schema is applied")
  void contextLoadsAndFlywayMigrationIsApplied() {
    Integer applied =
        jdbcTemplate.queryForObject(
            "SELECT count(*) FROM flyway_schema_history WHERE version = '1' AND success = true",
            Integer.class);
    assertThat(applied).isEqualTo(1);
    assertThat(jdbcTemplate.queryForObject("SELECT to_regclass('public.bets')::text", String.class))
        .isEqualTo("bets");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT to_regclass('public.settlement_outbox')::text", String.class))
        .isEqualTo("settlement_outbox");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT to_regclass('public.quarantine_buffer')::text", String.class))
        .isEqualTo("quarantine_buffer");
  }

  @Test
  @DisplayName("Hikari connection-init-sql applies lock_timeout=5s to every pooled connection")
  void lockTimeoutIsAppliedToEveryPooledConnection() throws Exception {
    HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
    assertThat(hikari.getConnectionInitSql()).isEqualTo("SET lock_timeout = '5000ms'");

    List<Connection> connections = new ArrayList<>();
    try {
      for (int i = 0; i < hikari.getMaximumPoolSize(); i++) {
        connections.add(dataSource.getConnection());
      }
      for (Connection connection : connections) {
        try (Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery("SHOW lock_timeout")) {
          assertThat(resultSet.next()).isTrue();
          assertThat(resultSet.getString(1)).isEqualTo("5s");
        }
      }
    } finally {
      for (Connection connection : connections) {
        connection.close();
      }
    }
  }
}
