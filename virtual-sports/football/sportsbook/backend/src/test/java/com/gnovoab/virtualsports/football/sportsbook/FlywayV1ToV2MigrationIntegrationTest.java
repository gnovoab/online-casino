package com.gnovoab.virtualsports.football.sportsbook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.sportsbook.support.SeededFlywayMigrationTemplate;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Sportsbook Flyway V1 -> V2 migration template coverage (board #145). Engine edge cases live in
 * {@code FlywayV1ToV2MigrationIntegrationTest} under #129; this test covers the Sportsbook legacy
 * rows, V2 column backfills, the relaxed selection_results message_id index and the replay lease
 * check constraint through the reusable {@link SeededFlywayMigrationTemplate}.
 */
@Testcontainers
@DisplayName("Sportsbook Flyway V1 -> V2 migration — seeded legacy rows and V2 invariants")
class FlywayV1ToV2MigrationIntegrationTest {

  private static final String MATCH_REQUESTED = "vf-mig-001";
  private static final String MATCH_ACTIVE = "vf-mig-002";
  private static final String SELECTION_HOME = "22222222-2222-2222-2222-222222222222";
  private static final String SELECTION_AWAY = "33333333-3333-3333-3333-333333333333";
  private static final String RESULT_MESSAGE_ID = "44444444-4444-4444-4444-444444444444";
  private static final String BET_ID = "55555555-5555-5555-5555-555555555555";
  private static final String PLAYER_ID = "66666666-6666-6666-6666-666666666666";
  private static final String OUTBOX_ID = "77777777-7777-7777-7777-777777777777";
  private static final String PROCESSED_MESSAGE_ID = "88888888-8888-8888-8888-888888888888";
  private static final String BUFFER_MESSAGE_ID = "99999999-9999-9999-9999-999999999999";

  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  private static SeededFlywayMigrationTemplate template() {
    return new SeededFlywayMigrationTemplate(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
  }

  @Test
  @DisplayName("V1 legacy rows in every table migrate cleanly and V2 backfills defaults safely")
  void seededLegacyV1RowsMigrateSafely() throws SQLException {
    template()
        .runSeededScenario(
            "1",
            "2",
            FlywayV1ToV2MigrationIntegrationTest::seedLegacyV1Rows,
            FlywayV1ToV2MigrationIntegrationTest::verifyMigratedLegacyRows);
  }

  @Test
  @DisplayName("V2 replay lease all-or-none constraint rejects partial lease columns")
  void v2ReplayLeaseConstraintRejectsPartialLeaseAssignments() throws SQLException {
    template()
        .runSeededScenario(
            "1",
            "2",
            FlywayV1ToV2MigrationIntegrationTest::seedMinimalLegacyMatch,
            FlywayV1ToV2MigrationIntegrationTest::verifyReplayLeaseConstraint);
  }

  private static void seedLegacyV1Rows(Connection connection) throws SQLException {
    try (Statement statement = connection.createStatement()) {
      statement.executeUpdate(
          "INSERT INTO matches (series_id, competition_id, home_team, away_team, kickoff_at,"
              + " last_applied_sequence, quarantined, quarantine_reason, quarantined_at,"
              + " replay_state, replay_requested_at, created_at, updated_at) VALUES"
              + " ('"
              + MATCH_REQUESTED
              + "', 'virtual-league-s1', 'Legacy Home', 'Legacy Away', '2026-12-18T13:30:00Z',"
              + " 3, true, 'INVALID_JSON', '2026-12-17T10:05:00Z', 'REQUESTED',"
              + " '2026-12-17T10:10:00Z', '2026-12-17T10:00:00Z', '2026-12-17T10:10:00Z'),"
              + " ('"
              + MATCH_ACTIVE
              + "', 'virtual-league-s1', 'Other Home', 'Other Away', '2026-12-18T15:00:00Z',"
              + " 0, false, NULL, NULL, 'NONE', NULL, '2026-12-17T10:00:00Z',"
              + " '2026-12-17T10:00:00Z')");
      statement.executeUpdate(
          "INSERT INTO market_selections (id, series_id, market_id, selection_code, status,"
              + " odds_value, odds_version, valid_until, last_feed_sequence, created_at,"
              + " updated_at) VALUES"
              + " ('"
              + SELECTION_HOME
              + "', '"
              + MATCH_REQUESTED
              + "', '1X2', 'HOME', 'OPEN', 2.10, 1, '2026-12-18T13:30:00Z', 3,"
              + " '2026-12-17T10:00:00Z', '2026-12-17T10:00:00Z'),"
              + " ('"
              + SELECTION_AWAY
              + "', '"
              + MATCH_REQUESTED
              + "', '1X2', 'AWAY', 'OPEN', 3.40, 1, '2026-12-18T13:30:00Z', 3,"
              + " '2026-12-17T10:00:00Z', '2026-12-17T10:00:00Z')");
      statement.executeUpdate(
          "INSERT INTO selection_results (selection_id, result, partial, recorded_at,"
              + " sequence_number, message_id) VALUES ('"
              + SELECTION_HOME
              + "', 'WON', false, '2026-12-17T11:00:00Z', 3, '"
              + RESULT_MESSAGE_ID
              + "')");
      statement.executeUpdate(
          "INSERT INTO bets (id, player_id, series_id, selection_id, market_id, selection_code,"
              + " stake, accepted_odds, odds_version, expected_odds, client_idempotency_key,"
              + " request_hash, status, payout_amount, finalize_deadline, created_at,"
              + " updated_at) VALUES ('"
              + BET_ID
              + "', '"
              + PLAYER_ID
              + "', '"
              + MATCH_REQUESTED
              + "', '"
              + SELECTION_HOME
              + "', '1X2', 'HOME', 2.50, 2.10, 1, 2.10, 'legacy-key-1', '"
              + "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
              + "', 'SETTLED_WON', 5.25, '2026-12-17T10:00:30Z', '2026-12-17T10:00:00Z',"
              + " '2026-12-17T11:00:00Z')");
      statement.executeUpdate(
          "INSERT INTO settlement_outbox (id, bet_id, player_id, operation, refund_reason,"
              + " amount, idempotency_key, status, attempt_count, next_attempt_at, created_at,"
              + " completed_at) VALUES ('"
              + OUTBOX_ID
              + "', '"
              + BET_ID
              + "', '"
              + PLAYER_ID
              + "', 'PAYOUT', NULL, 5.25, 'payout:"
              + BET_ID
              + "', 'DONE', 0, '2026-12-17T11:00:00Z', '2026-12-17T11:00:00Z',"
              + " '2026-12-17T11:00:01Z')");
      statement.executeUpdate(
          "INSERT INTO processed_feed_messages (message_id, series_id, sequence_number, partition,"
              + " kafka_offset, processed_at) VALUES ('"
              + PROCESSED_MESSAGE_ID
              + "', '"
              + MATCH_REQUESTED
              + "', 1, 0, 10, '2026-12-17T10:00:00Z')");
      statement.executeUpdate(
          "INSERT INTO quarantine_buffer (topic, partition, kafka_offset, series_id, message_id,"
              + " sequence_number, schema_version, payload, headers, error_code,"
              + " is_quarantine_trigger, received_at) VALUES ('vs.soccer.match-events.v1', 0, 11,"
              + " '"
              + MATCH_REQUESTED
              + "', '"
              + BUFFER_MESSAGE_ID
              + "', 2, 1, decode('7b7d', 'hex'), '{}'::jsonb, 'INVALID_JSON', true,"
              + " '2026-12-17T10:05:00Z')");
    }
  }

  private static void seedMinimalLegacyMatch(Connection connection) throws SQLException {
    try (Statement statement = connection.createStatement()) {
      statement.executeUpdate(
          "INSERT INTO matches (series_id, competition_id, home_team, away_team, kickoff_at,"
              + " created_at, updated_at) VALUES ('"
              + MATCH_ACTIVE
              + "', 'virtual-league-s1', 'Home', 'Away', '2026-12-18T15:00:00Z',"
              + " '2026-12-17T10:00:00Z', '2026-12-17T10:00:00Z')");
    }
  }

  private static void verifyMigratedLegacyRows(Connection connection) throws SQLException {
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection,
                "SELECT count(*) FROM flyway_schema_history WHERE version = '1' AND success = true"))
        .isEqualTo(1);
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection,
                "SELECT count(*) FROM flyway_schema_history WHERE version = '2' AND success = true"))
        .isEqualTo(1);

    assertThat(SeededFlywayMigrationTemplate.queryInt(connection, "SELECT count(*) FROM matches"))
        .isEqualTo(2);
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection, "SELECT count(*) FROM market_selections"))
        .isEqualTo(2);
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection, "SELECT count(*) FROM selection_results"))
        .isEqualTo(1);
    assertThat(SeededFlywayMigrationTemplate.queryInt(connection, "SELECT count(*) FROM bets"))
        .isEqualTo(1);
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection, "SELECT count(*) FROM settlement_outbox"))
        .isEqualTo(1);
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection, "SELECT count(*) FROM processed_feed_messages"))
        .isEqualTo(1);
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection, "SELECT count(*) FROM quarantine_buffer"))
        .isEqualTo(1);

    assertThat(
            SeededFlywayMigrationTemplate.queryString(
                connection,
                "SELECT competition_name FROM matches WHERE series_id = '" + MATCH_REQUESTED + "'"))
        .isEqualTo("Unknown competition");
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection,
                "SELECT count(*) FROM matches WHERE series_id = '"
                    + MATCH_REQUESTED
                    + "' AND replay_lease_owner IS NULL AND replay_lease_token IS NULL"
                    + " AND replay_lease_expires_at IS NULL AND quarantined = true"
                    + " AND replay_state = 'REQUESTED' AND last_applied_sequence = 3"))
        .isEqualTo(1);
    assertThat(
            SeededFlywayMigrationTemplate.queryString(
                connection,
                "SELECT competition_name || ':' || replay_state FROM matches WHERE series_id = '"
                    + MATCH_ACTIVE
                    + "'"))
        .isEqualTo("Unknown competition:NONE");
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection,
                "SELECT count(*) FROM market_selections WHERE market_name = ''"
                    + " AND selection_code = 'HOME' AND odds_value = 2.10"))
        .isEqualTo(1);
    assertThat(
            SeededFlywayMigrationTemplate.queryString(
                connection,
                "SELECT result || ':' || sequence_number::text || ':' || message_id::text"
                    + " FROM selection_results WHERE selection_id = '"
                    + SELECTION_HOME
                    + "'"))
        .isEqualTo("WON:3:" + RESULT_MESSAGE_ID);
    assertThat(
            SeededFlywayMigrationTemplate.queryString(
                connection,
                "SELECT status || ':' || payout_amount::text FROM bets WHERE id = '"
                    + BET_ID
                    + "'"))
        .isEqualTo("SETTLED_WON:5.25");
    assertThat(
            SeededFlywayMigrationTemplate.queryString(
                connection, "SELECT operation || ':' || status FROM settlement_outbox"))
        .isEqualTo("PAYOUT:DONE");
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection,
                "SELECT sequence_number FROM processed_feed_messages WHERE message_id = '"
                    + PROCESSED_MESSAGE_ID
                    + "'"))
        .isEqualTo(1);
    assertThat(
            SeededFlywayMigrationTemplate.queryString(
                connection,
                "SELECT error_code FROM quarantine_buffer WHERE series_id = '"
                    + MATCH_REQUESTED
                    + "'"))
        .isEqualTo("INVALID_JSON");

    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection,
                "SELECT count(*) FROM pg_constraint WHERE conname = 'selection_results_message_id_key'"))
        .isZero();
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection,
                "SELECT count(*) FROM pg_indexes WHERE schemaname = 'public'"
                    + " AND indexname = 'idx_selection_results_message'"))
        .isEqualTo(1);
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection,
                "SELECT count(*) FROM pg_constraint"
                    + " WHERE conname = 'matches_replay_lease_all_or_none'"))
        .isEqualTo(1);
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection,
                "SELECT count(*) FROM pg_indexes WHERE schemaname = 'public'"
                    + " AND indexname = 'idx_matches_replay_lease'"))
        .isEqualTo(1);

    // One RESULT event may now insert result rows for multiple selections with one message_id.
    try (Statement statement = connection.createStatement()) {
      assertThat(
              statement.executeUpdate(
                  "INSERT INTO selection_results (selection_id, result, partial, recorded_at,"
                      + " sequence_number, message_id) VALUES ('"
                      + SELECTION_AWAY
                      + "', 'LOST', false, '2026-12-17T11:00:00Z', 3, '"
                      + RESULT_MESSAGE_ID
                      + "')"))
          .isEqualTo(1);
      assertThat(
              statement.executeUpdate(
                  "INSERT INTO matches (series_id, competition_id, home_team, away_team, kickoff_at,"
                      + " created_at, updated_at) VALUES ('vf-mig-new', 'virtual-league-s1', 'New"
                      + " Home', 'New Away', '2026-12-18T16:30:00Z', '2026-12-17T10:00:00Z',"
                      + " '2026-12-17T10:00:00Z')"))
          .isEqualTo(1);
      assertThat(
              statement.executeUpdate(
                  "INSERT INTO market_selections (id, series_id, market_id, selection_code, status,"
                      + " odds_value, odds_version, valid_until, last_feed_sequence, created_at,"
                      + " updated_at) VALUES ('12121212-1212-1212-1212-121212121212', 'vf-mig-new',"
                      + " '1X2', 'HOME', 'OPEN', 1.50, 1, '2026-12-18T16:30:00Z', 1,"
                      + " '2026-12-17T10:00:00Z', '2026-12-17T10:00:00Z')"))
          .isEqualTo(1);
    }
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection,
                "SELECT count(*) FROM selection_results WHERE message_id = '"
                    + RESULT_MESSAGE_ID
                    + "'"))
        .isEqualTo(2);
    assertSqlFails(
        connection,
        "23505",
        "selection_results_pkey",
        "INSERT INTO selection_results (selection_id, result, partial, recorded_at,"
            + " sequence_number, message_id) VALUES ('"
            + SELECTION_AWAY
            + "', 'WON', false, '2026-12-17T11:00:00Z', 4, '"
            + BUFFER_MESSAGE_ID
            + "')");
    assertThat(
            SeededFlywayMigrationTemplate.queryString(
                connection, "SELECT competition_name FROM matches WHERE series_id = 'vf-mig-new'"))
        .isEqualTo("Unknown competition");
    assertThat(
            SeededFlywayMigrationTemplate.queryString(
                connection,
                "SELECT market_name FROM market_selections WHERE id ="
                    + " '12121212-1212-1212-1212-121212121212'"))
        .isEmpty();
  }

  private static void verifyReplayLeaseConstraint(Connection connection) throws SQLException {
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection,
                "SELECT count(*) FROM flyway_schema_history WHERE version = '2' AND success = true"))
        .isEqualTo(1);
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection,
                "SELECT count(*) FROM pg_constraint"
                    + " WHERE conname = 'matches_replay_lease_all_or_none'"))
        .isEqualTo(1);

    assertSqlFails(
        connection,
        "23514",
        "matches_replay_lease_all_or_none",
        "UPDATE matches SET replay_lease_owner = 'worker' WHERE series_id = '"
            + MATCH_ACTIVE
            + "'");
    assertSqlFails(
        connection,
        "23514",
        "matches_replay_lease_all_or_none",
        "UPDATE matches SET replay_lease_owner = 'worker',"
            + " replay_lease_token = '12121212-1212-1212-1212-121212121212'"
            + " WHERE series_id = '"
            + MATCH_ACTIVE
            + "'");
    assertSqlFails(
        connection,
        "23514",
        "matches_replay_lease_all_or_none",
        "UPDATE matches SET replay_lease_token = '12121212-1212-1212-1212-121212121212',"
            + " replay_lease_expires_at = now() WHERE series_id = '"
            + MATCH_ACTIVE
            + "'");
    // Owner and expiry stay NULL together, so only the expiry/token half is violated.
    assertSqlFails(
        connection,
        "23514",
        "matches_replay_lease_all_or_none",
        "UPDATE matches SET replay_lease_token = '12121212-1212-1212-1212-121212121212'"
            + " WHERE series_id = '"
            + MATCH_ACTIVE
            + "'");
    assertSqlFails(
        connection,
        "23514",
        "matches_replay_lease_all_or_none",
        "UPDATE matches SET replay_lease_expires_at = now() WHERE series_id = '"
            + MATCH_ACTIVE
            + "'");
    assertSqlFails(
        connection,
        "23514",
        "matches_replay_lease_all_or_none",
        "INSERT INTO matches (series_id, competition_id, home_team, away_team, kickoff_at,"
            + " quarantined, quarantine_reason, quarantined_at, replay_state, replay_lease_owner,"
            + " created_at, updated_at) VALUES ('vf-bad-lease', 'virtual-league-s1', 'H', 'A',"
            + " now(), true, 'X', now(), 'NONE', 'owner', now(), now())");

    try (Statement statement = connection.createStatement()) {
      assertThat(
              statement.executeUpdate(
                  "UPDATE matches SET replay_lease_owner = 'worker',"
                      + " replay_lease_token = '12121212-1212-1212-1212-121212121212',"
                      + " replay_lease_expires_at = now() WHERE series_id = '"
                      + MATCH_ACTIVE
                      + "'"))
          .isEqualTo(1);
      assertThat(
              statement.executeUpdate(
                  "UPDATE matches SET replay_lease_owner = NULL, replay_lease_token = NULL,"
                      + " replay_lease_expires_at = NULL WHERE series_id = '"
                      + MATCH_ACTIVE
                      + "'"))
          .isEqualTo(1);
    }
    assertThat(
            SeededFlywayMigrationTemplate.queryInt(
                connection,
                "SELECT count(*) FROM matches WHERE series_id = '"
                    + MATCH_ACTIVE
                    + "' AND replay_lease_owner IS NULL AND replay_lease_token IS NULL"
                    + " AND replay_lease_expires_at IS NULL"))
        .isEqualTo(1);
  }

  private static void assertSqlFails(
      Connection connection, String sqlState, String constraint, String sql) {
    assertThatThrownBy(
            () -> {
              try (Statement statement = connection.createStatement()) {
                statement.executeUpdate(sql);
              }
            })
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo(sqlState))
        .hasMessageContaining("\"" + constraint + "\"");
  }
}
