package com.gnovoab.virtualsports.football.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.dockerjava.api.command.InspectContainerResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@Testcontainers
@DisplayName("Engine Flyway Separate Roles — DDL role migrates, DML-only runtime role is bounded")
class FlywaySeparateRolesIntegrationTest {

  @Container static final SeparateRolesPostgres POSTGRES = new SeparateRolesPostgres();

  @DynamicPropertySource
  static void separateRoleProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", () -> "football_engine_app");
    registry.add("spring.datasource.password", () -> "football_engine_app");
    registry.add("spring.flyway.user", () -> "football_engine_flyway");
    registry.add("spring.flyway.password", () -> "football_engine_flyway");
  }

  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName(
      "Flyway V1+V2 migrate as DDL role and runtime role reads V2 columns but creates no tables")
  void flywayRoleMigratesAndRuntimeRoleCannotCreateTable() {
    assertThat(jdbcTemplate.queryForObject("SELECT current_user", String.class))
        .isEqualTo("football_engine_app");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE version = '1' AND success = true",
                Integer.class))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE version = '2' AND success = true",
                Integer.class))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT l.code, m.competition_id, mk.display_order, s.display_order"
                    + " FROM leagues l"
                    + " LEFT JOIN matches m ON m.league_id = l.id"
                    + " LEFT JOIN markets mk ON mk.series_id = m.series_id"
                    + " LEFT JOIN selections s ON s.market_id = mk.id"
                    + " LIMIT 0"))
        .isEmpty();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT tableowner FROM pg_tables"
                    + " WHERE schemaname = 'public' AND tablename = 'outbox_events'",
                String.class))
        .isEqualTo("football_engine_flyway");
    assertThatThrownBy(
            () -> jdbcTemplate.execute("CREATE TABLE runtime_role_should_not_create (id integer)"))
        .isInstanceOf(DataAccessException.class)
        .hasStackTraceContaining("permission denied");
  }

  @Test
  @DisplayName(
      "runtime role writes and reads V1/V2 columns while append-only results stay non-updatable")
  void runtimeRoleCanWriteAndReadV2Rows() {
    UUID leagueId = UUID.randomUUID();
    UUID marketId = UUID.randomUUID();
    UUID selectionId = UUID.randomUUID();
    jdbcTemplate.update(
        "INSERT INTO leagues (id, name, season, status, code, created_at)"
            + " VALUES (?, 'Runtime League', '2026', 'ACTIVE', 'virtual-league-s1', now())",
        leagueId);
    jdbcTemplate.update(
        "INSERT INTO matches (series_id, league_id, competition_id, competition_name, home_team,"
            + " away_team, scheduled_kickoff, kickoff_at, state, rng_seed, created_at, updated_at)"
            + " VALUES ('vf-runtime-001', ?, 'virtual-league-s1', 'Virtual Soccer League — Slice 1',"
            + " 'Home', 'Away', now(), now(), 'SCHEDULED', '7', now(), now())",
        leagueId);
    jdbcTemplate.update(
        "INSERT INTO markets (id, series_id, market_code, name, status, display_order,"
            + " created_at, updated_at)"
            + " VALUES (?, 'vf-runtime-001', '1X2', 'Match Result (1X2)', 'OPEN', 1, now(), now())",
        marketId);
    jdbcTemplate.update(
        "INSERT INTO selections (id, market_id, selection_code, status, odds_value, odds_version,"
            + " valid_until, display_order, created_at, updated_at)"
            + " VALUES (?, ?, 'HOME', 'OPEN', 2.10, 1, now() + interval '1 minute', 0, now(), now())",
        selectionId,
        marketId);

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT l.code || '|' || m.competition_id || '|' || mk.display_order || '|'"
                    + " || s.display_order FROM leagues l"
                    + " JOIN matches m ON m.league_id = l.id"
                    + " JOIN markets mk ON mk.series_id = m.series_id"
                    + " JOIN selections s ON s.market_id = mk.id"
                    + " WHERE m.series_id = 'vf-runtime-001'",
                String.class))
        .isEqualTo("virtual-league-s1|virtual-league-s1|1|0");
    jdbcTemplate.update("UPDATE selections SET display_order = 2 WHERE id = ?", selectionId);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT display_order FROM selections WHERE id = ?", Integer.class, selectionId))
        .isEqualTo(2);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT has_table_privilege(current_user, 'selection_results', 'UPDATE')",
                Boolean.class))
        .isFalse();
  }

  private static final class SeparateRolesPostgres
      extends PostgreSQLContainer<SeparateRolesPostgres> {

    private static final String[] ROLE_SQL = {
      "CREATE ROLE football_engine_flyway LOGIN PASSWORD 'football_engine_flyway'",
      "CREATE ROLE football_engine_app LOGIN PASSWORD 'football_engine_app'",
      "REVOKE CREATE ON SCHEMA public FROM PUBLIC",
      "GRANT ALL ON SCHEMA public TO football_engine_flyway",
      "GRANT USAGE ON SCHEMA public TO football_engine_app",
      "ALTER DEFAULT PRIVILEGES FOR ROLE football_engine_flyway IN SCHEMA public"
          + " GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO football_engine_app",
      "ALTER DEFAULT PRIVILEGES FOR ROLE football_engine_flyway IN SCHEMA public"
          + " GRANT USAGE, SELECT ON SEQUENCES TO football_engine_app"
    };

    private SeparateRolesPostgres() {
      super("postgres:16-alpine");
    }

    @Override
    protected void containerIsStarted(InspectContainerResponse containerInfo) {
      super.containerIsStarted(containerInfo);
      try (Connection connection =
              DriverManager.getConnection(getJdbcUrl(), getUsername(), getPassword());
          Statement statement = connection.createStatement()) {
        for (String sql : ROLE_SQL) {
          statement.execute(sql);
        }
      } catch (SQLException ex) {
        throw new IllegalStateException("Failed to bootstrap Engine separate test roles", ex);
      }
    }
  }
}
