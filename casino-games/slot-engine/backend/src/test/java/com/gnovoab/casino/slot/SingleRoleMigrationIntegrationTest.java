package com.gnovoab.casino.slot;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.casino.slot.config.FlywayConfig;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** Hosted UAT runs one role for migrations and runtime (ADR-008 12.4, waiver #245). */
class SingleRoleMigrationIntegrationTest {

  @Test
  void slotEngineAppOwningItsDatabaseCanMigrateAndUseIt() throws Exception {
    SlotEnginePostgres.register((name, value) -> {});
    try (Connection admin =
            DriverManager.getConnection(
                SlotEnginePostgres.adminJdbcUrl(),
                SlotEnginePostgres.ADMIN_USER,
                SlotEnginePostgres.ADMIN_PASSWORD);
        Statement statement = admin.createStatement()) {
      statement.execute("CREATE DATABASE slot_single_role OWNER slot_engine_app");
    }
    String url = SlotEnginePostgres.databaseJdbcUrl("slot_single_role");
    MockEnvironment env =
        new MockEnvironment()
            .withProperty("spring.datasource.url", url)
            .withProperty("spring.flyway.user", SlotEnginePostgres.APP_USER)
            .withProperty("spring.flyway.password", SlotEnginePostgres.APP_PASSWORD);

    Flyway flyway = new FlywayConfig().flyway(env);
    assertThat(flyway.migrate().success).isTrue();
    assertThat(flyway.getConfiguration().getIgnoreMigrationPatterns()).hasSize(1);
    assertThat(flyway.getConfiguration().getConnectRetries()).isEqualTo(6);

    try (Connection app =
            DriverManager.getConnection(
                url, SlotEnginePostgres.APP_USER, SlotEnginePostgres.APP_PASSWORD);
        Statement statement = app.createStatement();
        ResultSet rows = statement.executeQuery("SELECT count(*) FROM game_rounds")) {
      assertThat(rows.next()).isTrue();
      assertThat(rows.getInt(1)).isZero();
    }
  }
}
