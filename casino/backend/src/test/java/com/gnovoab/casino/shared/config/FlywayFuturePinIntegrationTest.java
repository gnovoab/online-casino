package com.gnovoab.casino.shared.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.pattern.ValidatePattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@DisplayName("Flyway '*:future' pin: rollback to an older app tolerates newer migrations (#278)")
class FlywayFuturePinIntegrationTest {

  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  private static PGSimpleDataSource dataSource(String schema) {
    PGSimpleDataSource ds = new PGSimpleDataSource();
    ds.setUrl(POSTGRES.getJdbcUrl());
    ds.setUser(POSTGRES.getUsername());
    ds.setPassword(POSTGRES.getPassword());
    ds.setCurrentSchema(schema);
    return ds;
  }

  /** Applies the production migrations plus an extra V999 as "release N". */
  private static void migrateAsNewerRelease(PGSimpleDataSource ds, Path extra) throws Exception {
    Files.writeString(
        extra.resolve("V999__future_additive.sql"), "CREATE TABLE future_probe (id integer);");
    Flyway.configure()
        .dataSource(ds)
        .createSchemas(true)
        .locations("classpath:db/migration", "filesystem:" + extra)
        .load()
        .migrate();
  }

  @Test
  @DisplayName("built configuration pins ignoreMigrationPatterns to *:future only")
  void pinIsPresentOnBuiltConfiguration() {
    var patterns =
        FlywayConfig.flywayConfiguration(dataSource("public")).getIgnoreMigrationPatterns();

    assertThat(patterns).hasSize(1);
    assertThat(patterns[0]).isEqualTo(ValidatePattern.fromPattern("*:future"));
  }

  @Test
  @DisplayName("older-app configuration migrates and validates a DB holding an unknown future migration")
  void olderAppToleratesFutureMigration(@TempDir Path extra) throws Exception {
    PGSimpleDataSource ds = dataSource("rollback_ok");
    migrateAsNewerRelease(ds, extra);

    Flyway older = FlywayConfig.flywayConfiguration(ds).createSchemas(true).load();
    older.migrate();
    older.validate();

    assertThat(older.info().all())
        .anySatisfy(
            m -> {
              assertThat(m.getVersion().getVersion()).isEqualTo("999");
              assertThat(m.getState().isApplied()).isTrue();
            });
  }

  @Test
  @DisplayName("control: with the pin removed the same DB is rejected (test is meaningful)")
  void withoutPinFutureMigrationIsRejected(@TempDir Path extra) throws Exception {
    PGSimpleDataSource ds = dataSource("rollback_control");
    migrateAsNewerRelease(ds, extra);

    Flyway unpinned =
        FlywayConfig.flywayConfiguration(ds).ignoreMigrationPatterns("*:missing").load();

    assertThatThrownBy(unpinned::validate).isInstanceOf(FlywayException.class);
  }
}
