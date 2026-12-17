package com.gnovoab.virtualsports.football.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.engine.league.League;
import com.gnovoab.virtualsports.football.engine.league.LeagueProperties;
import com.gnovoab.virtualsports.football.engine.league.LeagueService;
import com.gnovoab.virtualsports.football.engine.league.persistence.LeagueRepository;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@DisplayName("Engine Flyway V1 -> V2 migration — seeded legacy rows migrate safely")
class FlywayV1ToV2MigrationIntegrationTest {

  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  private static final String LEGACY_INACTIVE_ID = "11111111-1111-1111-1111-111111111111";
  private static final String ACTIVE_EARLIEST_ID = "22222222-2222-2222-2222-222222222222";
  private static final String ACTIVE_LATER_ID = "33333333-3333-3333-3333-333333333333";
  private static final String MARKET_ID = "44444444-4444-4444-4444-444444444444";
  private static final String SELECTION_ID = "55555555-5555-5555-5555-555555555555";

  private static Flyway flyway() {
    return Flyway.configure()
        .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
        .load();
  }

  private static Flyway flywayTo(String target) {
    return Flyway.configure()
        .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
        .target(target)
        .load();
  }

  private static void resetToV1() {
    Flyway.configure()
        .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
        .cleanDisabled(false)
        .load()
        .clean();
    flywayTo("1").migrate();
  }

  @Test
  @DisplayName("multiple seeded leagues/active rows migrate cleanly and V2 columns are queryable")
  void migratesSeededV1RowsSafely() throws Exception {
    resetToV1();
    seedLegacyV1Rows();
    flyway().migrate();

    try (Connection connection =
            DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Statement statement = connection.createStatement()) {
      assertThat(
              queryInt(
                  statement,
                  "SELECT count(*) FROM flyway_schema_history WHERE version = '2' AND success = true"))
          .isEqualTo(1);
      assertThat(
              queryInt(
                  statement,
                  "SELECT count(*) FROM flyway_schema_history WHERE version = '1' AND success = true"))
          .isEqualTo(1);

      Map<String, String> leagueRows = new java.util.HashMap<>();
      try (var resultSet =
          statement.executeQuery("SELECT id::text, status, code FROM leagues ORDER BY id")) {
        while (resultSet.next()) {
          leagueRows.put(
              resultSet.getString(1), resultSet.getString(2) + "|" + resultSet.getString(3));
        }
      }
      assertThat(leagueRows)
          .containsEntry(ACTIVE_EARLIEST_ID, "ACTIVE|virtual-league-s1")
          .containsEntry(
              ACTIVE_LATER_ID, "INACTIVE|legacy-league-" + ACTIVE_LATER_ID.replace("-", ""))
          .containsEntry(
              LEGACY_INACTIVE_ID, "INACTIVE|legacy-league-" + LEGACY_INACTIVE_ID.replace("-", ""));
      assertThat(
              leagueRows.values().stream()
                  .map(value -> value.substring(value.indexOf('|') + 1))
                  .toList())
          .doesNotHaveDuplicates();
      assertThat(queryInt(statement, "SELECT count(*) FROM leagues WHERE status = 'ACTIVE'"))
          .isEqualTo(1);

      try (var resultSet =
          statement.executeQuery(
              "SELECT l.code, m.competition_id, m.competition_name FROM matches m"
                  + " JOIN leagues l ON l.id = m.league_id ORDER BY m.series_id")) {
        assertThat(resultSet.next()).isTrue();
        assertThat(resultSet.getString(1)).isEqualTo("virtual-league-s1");
        assertThat(resultSet.getString(2)).isEqualTo("virtual-league-s1");
        assertThat(resultSet.getString(3)).isEqualTo("Legacy Active Alpha");
        assertThat(resultSet.next()).isTrue();
        assertThat(resultSet.getString(1))
            .isEqualTo("legacy-league-" + ACTIVE_LATER_ID.replace("-", ""));
        assertThat(resultSet.getString(2))
            .isEqualTo("legacy-league-" + ACTIVE_LATER_ID.replace("-", ""));
        assertThat(resultSet.getString(3)).isEqualTo("Legacy Active Beta");
        assertThat(resultSet.next()).isFalse();
      }
      assertThat(
              queryInt(
                  statement, "SELECT display_order FROM markets WHERE id = '" + MARKET_ID + "'"))
          .isZero();
      assertThat(
              queryInt(
                  statement,
                  "SELECT display_order FROM selections WHERE id = '" + SELECTION_ID + "'"))
          .isZero();

      assertThatThrownBy(() ->
              statement.execute(
                  "INSERT INTO leagues (id, code, name, season, status, created_at)"
                      + " VALUES ('66666666-6666-6666-6666-666666666666',"
                      + " 'virtual-league-s1', 'Duplicate', '2026', 'INACTIVE', now())"))
          .isInstanceOf(SQLException.class);
      assertThatThrownBy(() ->
              statement.execute(
                  "INSERT INTO leagues (id, code, name, season, status, created_at)"
                      + " VALUES ('77777777-7777-7777-7777-777777777777',"
                      + " 'another-league', 'Second active', '2026', 'ACTIVE', now())"))
          .isInstanceOf(SQLException.class);
    }
  }

  @Test
  @DisplayName("INACTIVE-only V1 rows migrate and LeagueService creates the active reserved code")
  void inactiveOnlyLegacyLeaguesAllowActiveLeagueCreation() throws Exception {
    resetToV1();
    seedInactiveOnlyV1Row();
    flyway().migrate();

    try (Connection connection =
            DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Statement statement = connection.createStatement()) {
      assertThat(
              queryInt(
                  statement,
                  "SELECT count(*) FROM flyway_schema_history WHERE version = '2' AND success = true"))
          .isEqualTo(1);
      assertThat(queryInt(statement, "SELECT count(*) FROM leagues WHERE status = 'ACTIVE'"))
          .isZero();
      assertThat(
              queryInt(
                  statement,
                  "SELECT count(*) FROM leagues WHERE code = 'legacy-league-"
                      + LEGACY_INACTIVE_ID.replace("-", "")
                      + "'"))
          .isEqualTo(1);
      assertThat(
              queryInt(statement, "SELECT count(*) FROM leagues WHERE code = 'virtual-league-s1'"))
          .isZero();
    }

    DriverManagerDataSource dataSource =
        new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    JdbcClient jdbcClient = JdbcClient.create(dataSource);
    LeagueService leagueService =
        new LeagueService(
            new LeagueRepository(jdbcClient),
            new LeagueProperties("virtual-league-s1", "Virtual Soccer League — Slice 1", "2026"),
            jdbcClient);
    TransactionTemplate transactionTemplate =
        new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    Instant now = Instant.parse("2026-12-17T12:00:00Z");

    League created =
        Objects.requireNonNull(
            transactionTemplate.execute(status -> leagueService.ensureActiveLeague(now)));

    assertThat(created.code()).isEqualTo("virtual-league-s1");
    assertThat(created.status()).isEqualTo("ACTIVE");
    League repeated =
        Objects.requireNonNull(
            transactionTemplate.execute(
                status -> leagueService.ensureActiveLeague(now.plusSeconds(30))));
    assertThat(repeated).isEqualTo(created);
    assertThat(
            jdbcClient
                .sql("SELECT count(*) FROM leagues WHERE status = 'ACTIVE'")
                .query(Integer.class)
                .single())
        .isEqualTo(1);
  }

  private static void seedInactiveOnlyV1Row() throws SQLException {
    try (Connection connection =
            DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Statement statement = connection.createStatement()) {
      statement.execute(
          "INSERT INTO leagues (id, name, season, status, created_at) VALUES ('"
              + LEGACY_INACTIVE_ID
              + "', 'Legacy Inactive', '2025', 'INACTIVE', '2026-01-01T00:00:00Z')");
    }
  }

  private static int queryInt(Statement statement, String sql) throws SQLException {
    try (var resultSet = statement.executeQuery(sql)) {
      resultSet.next();
      return resultSet.getInt(1);
    }
  }

  private static void seedLegacyV1Rows() throws SQLException {
    try (Connection connection =
            DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Statement statement = connection.createStatement()) {
      statement.execute(
          "INSERT INTO leagues (id, name, season, status, created_at) VALUES"
              + " ('"
              + LEGACY_INACTIVE_ID
              + "', 'Legacy Inactive', '2025', 'INACTIVE', '2026-01-01T00:00:00Z'),"
              + " ('"
              + ACTIVE_EARLIEST_ID
              + "', 'Legacy Active Alpha', '2026', 'ACTIVE', '2026-02-01T00:00:00Z'),"
              + " ('"
              + ACTIVE_LATER_ID
              + "', 'Legacy Active Beta', '2026', 'ACTIVE', '2026-03-01T00:00:00Z')");
      statement.execute(
          "INSERT INTO matches (series_id, league_id, home_team, away_team, scheduled_kickoff,"
              + " kickoff_at, state, rng_seed, created_at, updated_at) VALUES"
              + " ('vf-legacy-001', '"
              + ACTIVE_EARLIEST_ID
              + "', 'Alpha Home', 'Alpha Away', '2026-04-01T12:00:00Z', '2026-04-01T12:00:00Z',"
              + " 'SCHEDULED', '1', '2026-03-01T00:00:00Z', '2026-03-01T00:00:00Z'),"
              + " ('vf-legacy-002', '"
              + ACTIVE_LATER_ID
              + "', 'Beta Home', 'Beta Away', '2026-04-01T15:00:00Z', '2026-04-01T15:00:00Z',"
              + " 'SCHEDULED', '2', '2026-03-01T00:00:00Z', '2026-03-01T00:00:00Z')");
      statement.execute(
          "INSERT INTO markets (id, series_id, market_code, name, status, created_at, updated_at)"
              + " VALUES ('"
              + MARKET_ID
              + "', 'vf-legacy-001', '1X2', 'Match Result (1X2)', 'OPEN',"
              + " '2026-03-01T00:00:00Z', '2026-03-01T00:00:00Z')");
      statement.execute(
          "INSERT INTO selections (id, market_id, selection_code, status, odds_value, odds_version,"
              + " valid_until, created_at, updated_at) VALUES ('"
              + SELECTION_ID
              + "', '"
              + MARKET_ID
              + "', 'HOME', 'OPEN', 2.10, 1, '2026-04-01T12:00:00Z',"
              + " '2026-03-01T00:00:00Z', '2026-03-01T00:00:00Z')");
    }
  }
}
