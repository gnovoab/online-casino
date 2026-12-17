package com.gnovoab.casino.slot;

import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * Shared PostgreSQL 16 Testcontainers instance initialized with the same bootstrap SQL used by the
 * local Docker Compose stack, so tests exercise the real flyway/app role split and database
 * isolation.
 */
final class SlotEnginePostgres {

  static final String APP_USER = "slot_engine_app";
  static final String APP_PASSWORD = "slot_engine_app_dev";
  static final String FLYWAY_USER = "slot_engine_flyway";
  static final String FLYWAY_PASSWORD = "slot_engine_flyway_dev";
  static final String ADMIN_USER = "test";
  static final String ADMIN_PASSWORD = "test";

  static final PostgreSQLContainer<?> CONTAINER =
      new PostgreSQLContainer<>("postgres:16-alpine")
          .withDatabaseName("postgres")
          .withUsername(ADMIN_USER)
          .withPassword(ADMIN_PASSWORD)
          .withCopyFileToContainer(
              MountableFile.forHostPath(locateInitScript()),
              "/docker-entrypoint-initdb.d/01-slot-engine-bootstrap.sql");

  private SlotEnginePostgres() {}

  static synchronized void register(DynamicPropertyRegistry registry) {
    if (!CONTAINER.isRunning()) {
      CONTAINER.start();
    }
    registry.add("spring.datasource.url", SlotEnginePostgres::slotEngineJdbcUrl);
    registry.add("spring.datasource.username", () -> APP_USER);
    registry.add("spring.datasource.password", () -> APP_PASSWORD);
    registry.add("spring.flyway.user", () -> FLYWAY_USER);
    registry.add("spring.flyway.password", () -> FLYWAY_PASSWORD);
  }

  static String slotEngineJdbcUrl() {
    return databaseJdbcUrl("slot_engine");
  }

  static String adminJdbcUrl() {
    return databaseJdbcUrl("postgres");
  }

  static String databaseJdbcUrl(String database) {
    if (!CONTAINER.isRunning()) {
      throw new IllegalStateException("PostgreSQL test container has not been started");
    }
    return "jdbc:postgresql://"
        + CONTAINER.getHost()
        + ":"
        + CONTAINER.getMappedPort(5432)
        + "/"
        + database;
  }

  private static Path locateInitScript() {
    Path relative =
        Path.of("..", "docker", "postgres", "init", "01-slot-engine-bootstrap.sql")
            .toAbsolutePath()
            .normalize();
    if (Files.isRegularFile(relative)) {
      return relative;
    }
    for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
      Path candidate = dir.resolve("docker/postgres/init/01-slot-engine-bootstrap.sql");
      if (Files.isRegularFile(candidate)) {
        return candidate;
      }
      Path nested =
          dir.resolve("casino-games/slot-engine/docker/postgres/init/01-slot-engine-bootstrap.sql");
      if (Files.isRegularFile(nested)) {
        return nested;
      }
    }
    throw new IllegalStateException(
        "Could not locate docker/postgres/init/01-slot-engine-bootstrap.sql from "
            + Path.of("").toAbsolutePath());
  }
}
