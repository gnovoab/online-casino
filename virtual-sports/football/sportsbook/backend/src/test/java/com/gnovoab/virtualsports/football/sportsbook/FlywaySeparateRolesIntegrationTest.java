package com.gnovoab.virtualsports.football.sportsbook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.dockerjava.api.command.InspectContainerResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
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
@DisplayName(
    "Sportsbook Flyway Separate Roles — DDL role migrates, DML-only runtime role is bounded")
class FlywaySeparateRolesIntegrationTest {

  @Container static final SeparateRolesPostgres POSTGRES = new SeparateRolesPostgres();

  @DynamicPropertySource
  static void separateRoleProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", () -> "football_sportsbook_app");
    registry.add("spring.datasource.password", () -> "football_sportsbook_app");
    registry.add("spring.flyway.user", () -> "football_sportsbook_flyway");
    registry.add("spring.flyway.password", () -> "football_sportsbook_flyway");
  }

  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("Flyway migrates as the DDL role and the runtime role cannot create tables")
  void flywayRoleMigratesAndRuntimeRoleCannotCreateTable() {
    assertThat(jdbcTemplate.queryForObject("SELECT current_user", String.class))
        .isEqualTo("football_sportsbook_app");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE version = '1' AND success = true",
                Integer.class))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT tableowner FROM pg_tables"
                    + " WHERE schemaname = 'public' AND tablename = 'bets'",
                String.class))
        .isEqualTo("football_sportsbook_flyway");
    assertThatThrownBy(
            () -> jdbcTemplate.execute("CREATE TABLE runtime_role_should_not_create (id integer)"))
        .isInstanceOf(DataAccessException.class)
        .hasStackTraceContaining("permission denied");
  }

  private static final class SeparateRolesPostgres
      extends PostgreSQLContainer<SeparateRolesPostgres> {

    private static final String[] ROLE_SQL = {
      "CREATE ROLE football_sportsbook_flyway LOGIN PASSWORD 'football_sportsbook_flyway'",
      "CREATE ROLE football_sportsbook_app LOGIN PASSWORD 'football_sportsbook_app'",
      "REVOKE CREATE ON SCHEMA public FROM PUBLIC",
      "GRANT ALL ON SCHEMA public TO football_sportsbook_flyway",
      "GRANT USAGE ON SCHEMA public TO football_sportsbook_app",
      "ALTER DEFAULT PRIVILEGES FOR ROLE football_sportsbook_flyway IN SCHEMA public"
          + " GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO football_sportsbook_app",
      "ALTER DEFAULT PRIVILEGES FOR ROLE football_sportsbook_flyway IN SCHEMA public"
          + " GRANT USAGE, SELECT ON SEQUENCES TO football_sportsbook_app"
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
        throw new IllegalStateException("Failed to bootstrap Sportsbook separate test roles", ex);
      }
    }
  }
}
