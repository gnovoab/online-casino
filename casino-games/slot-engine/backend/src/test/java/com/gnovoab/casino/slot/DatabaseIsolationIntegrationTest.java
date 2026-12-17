package com.gnovoab.casino.slot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest
@ActiveProfiles("dev")
@DisplayName("Database Isolation — dedicated slot_engine DB & least-privilege runtime role")
class DatabaseIsolationIntegrationTest {

  @DynamicPropertySource
  static void databaseProperties(DynamicPropertyRegistry registry) {
    SlotEnginePostgres.register(registry);
  }

  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName(
      "Runtime role connects only to slot_engine with DML on game_rounds and no DDL/history access")
  void runtimeRoleIsLeastPrivilegeOnSlotEngine() {
    assertThat(jdbcTemplate.queryForObject("SELECT current_database()", String.class))
        .isEqualTo("slot_engine");
    assertThat(jdbcTemplate.queryForObject("SELECT current_user", String.class))
        .isEqualTo(SlotEnginePostgres.APP_USER);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT has_schema_privilege(current_user, 'public', 'CREATE')", Boolean.class))
        .isFalse();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT has_table_privilege(current_user, 'public.game_rounds', 'SELECT')",
                Boolean.class))
        .isTrue();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT has_table_privilege(current_user, 'public.game_rounds', 'INSERT')",
                Boolean.class))
        .isTrue();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT has_table_privilege(current_user, 'public.game_rounds', 'UPDATE')",
                Boolean.class))
        .isTrue();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT has_table_privilege(current_user, 'public.game_rounds', 'DELETE')",
                Boolean.class))
        .isTrue();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT has_table_privilege(current_user, 'public.game_rounds', 'TRUNCATE')",
                Boolean.class))
        .isFalse();

    Map<String, Object> roleAttributes =
        jdbcTemplate.queryForMap(
            "SELECT rolsuper, rolcreatedb, rolcreaterole FROM pg_roles WHERE rolname = current_user");
    assertThat(roleAttributes.get("rolsuper")).isEqualTo(false);
    assertThat(roleAttributes.get("rolcreatedb")).isEqualTo(false);
    assertThat(roleAttributes.get("rolcreaterole")).isEqualTo(false);

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT tableowner FROM pg_tables WHERE schemaname = 'public' AND tablename = 'game_rounds'",
                String.class))
        .isEqualTo(SlotEnginePostgres.FLYWAY_USER);

    assertThatThrownBy(() -> jdbcTemplate.queryForList("SELECT * FROM flyway_schema_history"))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(
            () -> jdbcTemplate.execute("CREATE TABLE should_not_be_created (id integer)"))
        .isInstanceOf(DataAccessException.class);
  }

  @Test
  @DisplayName(
      "Runtime role has no explicit grants and no access to decoy casino tables on a shared"
          + " server")
  void runtimeRoleHasNoAccessToCasinoDatabaseTables() throws Exception {
    // Shared-server precondition (documented in README): PostgreSQL grants PUBLIC CONNECT/TEMP on
    // newly created databases by default. This test deliberately does NOT revoke PUBLIC; it proves
    // slot_engine_app received no explicit privileges on the decoy casino database/table and cannot
    // query, mutate, or create tables there. Local Compose isolates by running a dedicated
    // instance.
    try (Connection admin =
            DriverManager.getConnection(
                SlotEnginePostgres.adminJdbcUrl(),
                SlotEnginePostgres.ADMIN_USER,
                SlotEnginePostgres.ADMIN_PASSWORD);
        Statement statement = admin.createStatement()) {
      statement.execute("CREATE DATABASE casino");
    }

    try (Connection casinoAdmin =
            DriverManager.getConnection(
                SlotEnginePostgres.databaseJdbcUrl("casino"),
                SlotEnginePostgres.ADMIN_USER,
                SlotEnginePostgres.ADMIN_PASSWORD);
        Statement statement = casinoAdmin.createStatement()) {
      statement.execute(
          "CREATE TABLE players (id UUID PRIMARY KEY, username VARCHAR(32) NOT NULL)");
      statement.execute(
          "INSERT INTO players (id, username) VALUES (gen_random_uuid(), 'casino-player')");
    }

    try (Connection admin =
            DriverManager.getConnection(
                SlotEnginePostgres.adminJdbcUrl(),
                SlotEnginePostgres.ADMIN_USER,
                SlotEnginePostgres.ADMIN_PASSWORD);
        Statement statement = admin.createStatement()) {
      try (ResultSet resultSet =
          statement.executeQuery(
              "SELECT has_database_privilege('"
                  + SlotEnginePostgres.APP_USER
                  + "', 'casino', 'CREATE')")) {
        assertThat(resultSet.next()).isTrue();
        assertThat(resultSet.getBoolean(1)).isFalse();
      }
      try (ResultSet resultSet =
          statement.executeQuery(
              "SELECT count(*) FROM pg_database d CROSS JOIN LATERAL"
                  + " aclexplode(COALESCE(d.datacl, acldefault('d', d.datdba))) a"
                  + " JOIN pg_roles r ON r.oid = a.grantee WHERE d.datname = 'casino'"
                  + " AND r.rolname = '"
                  + SlotEnginePostgres.APP_USER
                  + "'")) {
        assertThat(resultSet.next()).isTrue();
        assertThat(resultSet.getInt(1)).isZero();
      }
    }

    try (Connection casinoAdmin =
            DriverManager.getConnection(
                SlotEnginePostgres.databaseJdbcUrl("casino"),
                SlotEnginePostgres.ADMIN_USER,
                SlotEnginePostgres.ADMIN_PASSWORD);
        Statement statement = casinoAdmin.createStatement();
        ResultSet resultSet =
            statement.executeQuery(
                "SELECT has_table_privilege('"
                    + SlotEnginePostgres.APP_USER
                    + "', 'public.players', 'SELECT')")) {
      assertThat(resultSet.next()).isTrue();
      assertThat(resultSet.getBoolean(1)).isFalse();
    }

    try (Connection casinoAdmin =
            DriverManager.getConnection(
                SlotEnginePostgres.databaseJdbcUrl("casino"),
                SlotEnginePostgres.ADMIN_USER,
                SlotEnginePostgres.ADMIN_PASSWORD);
        Statement statement = casinoAdmin.createStatement();
        ResultSet resultSet =
            statement.executeQuery(
                "SELECT count(*) FROM pg_class c CROSS JOIN LATERAL"
                    + " aclexplode(COALESCE(c.relacl, acldefault('r', c.relowner))) a"
                    + " JOIN pg_roles r ON r.oid = a.grantee WHERE c.relname = 'players'"
                    + " AND r.rolname = '"
                    + SlotEnginePostgres.APP_USER
                    + "'")) {
      assertThat(resultSet.next()).isTrue();
      assertThat(resultSet.getInt(1)).isZero();
    }

    try (Connection appCasino =
            DriverManager.getConnection(
                SlotEnginePostgres.databaseJdbcUrl("casino"),
                SlotEnginePostgres.APP_USER,
                SlotEnginePostgres.APP_PASSWORD);
        Statement statement = appCasino.createStatement()) {
      assertThatThrownBy(() -> statement.executeQuery("SELECT * FROM players"))
          .isInstanceOf(SQLException.class)
          .hasMessageContaining("permission denied");
      assertThatThrownBy(() -> statement.execute("DELETE FROM players"))
          .isInstanceOf(SQLException.class)
          .hasMessageContaining("permission denied");
      assertThatThrownBy(() -> statement.execute("CREATE TABLE app_should_not_create (id integer)"))
          .isInstanceOf(SQLException.class)
          .hasMessageContaining("permission denied");
    }

    // The bootstrap revokes PUBLIC on the maintenance database, so the runtime role cannot connect
    // there either.
    assertThatThrownBy(() ->
            DriverManager.getConnection(
                SlotEnginePostgres.adminJdbcUrl(),
                SlotEnginePostgres.APP_USER,
                SlotEnginePostgres.APP_PASSWORD))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("permission denied");
  }
}
