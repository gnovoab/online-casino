package com.gnovoab.casino.slot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest
@ActiveProfiles("dev")
@DisplayName("Flyway V1 — game_rounds schema, constraints, indexes & migration role")
class FlywayMigrationIntegrationTest {

  private static final Instant T0 = Instant.parse("2026-12-17T12:00:00Z");
  private static final String HASH = "a".repeat(64);

  @DynamicPropertySource
  static void databaseProperties(DynamicPropertyRegistry registry) {
    SlotEnginePostgres.register(registry);
  }

  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("Flyway V1 was applied on PostgreSQL 16 by the dedicated migration role")
  void migrationAppliedByFlywayRole() throws Exception {
    try (Connection admin =
            DriverManager.getConnection(
                SlotEnginePostgres.slotEngineJdbcUrl(),
                SlotEnginePostgres.ADMIN_USER,
                SlotEnginePostgres.ADMIN_PASSWORD);
        Statement statement = admin.createStatement();
        ResultSet resultSet =
            statement.executeQuery(
                "SELECT version, success, installed_by FROM flyway_schema_history ORDER BY installed_rank")) {
      assertThat(resultSet.next()).isTrue();
      assertThat(resultSet.getString("version")).isEqualTo("1");
      assertThat(resultSet.getBoolean("success")).isTrue();
      assertThat(resultSet.getString("installed_by")).isEqualTo(SlotEnginePostgres.FLYWAY_USER);
      assertThat(resultSet.next()).isFalse();
    }

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT tableowner FROM pg_tables WHERE schemaname = 'public' AND tablename = 'game_rounds'",
                String.class))
        .isEqualTo(SlotEnginePostgres.FLYWAY_USER);
  }

  @Test
  @DisplayName("Bootstrap SQL can be re-run idempotently on an initialized database")
  void bootstrapScriptIsIdempotent() throws Exception {
    var result =
        SlotEnginePostgres.CONTAINER.execInContainer(
            "psql",
            "-v",
            "ON_ERROR_STOP=1",
            "-U",
            SlotEnginePostgres.ADMIN_USER,
            "-d",
            "postgres",
            "-f",
            "/docker-entrypoint-initdb.d/01-slot-engine-bootstrap.sql");
    assertThat(result.getExitCode()).isZero();
    assertThat(result.getStderr()).doesNotContain("ERROR");
  }

  @Test
  @DisplayName("game_rounds exposes the architecture §5 columns, indexes, and constraints")
  void schemaMatchesArchitectureContract() {
    List<String> columns =
        jdbcTemplate.queryForList(
            "SELECT column_name FROM information_schema.columns WHERE table_schema = 'public' AND table_name = 'game_rounds'",
            String.class);
    assertThat(columns)
        .containsExactlyInAnyOrder(
            "id",
            "player_id",
            "game_id",
            "client_idempotency_key",
            "request_hash",
            "status",
            "coin_value_minor",
            "total_bet_minor",
            "total_win_minor",
            "math_model_id",
            "math_version",
            "math_hash",
            "steps",
            "balance_after_wager_minor",
            "balance_after_payout_minor",
            "failure_code",
            "failure_http_status",
            "attempt_count",
            "next_retry_at",
            "locked_until",
            "lease_owner",
            "lease_token",
            "created_at",
            "updated_at",
            "settled_at");

    Map<String, String> indexes = new HashMap<>();
    jdbcTemplate.query(
        "SELECT indexname, indexdef FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'game_rounds'",
        resultSet -> {
          indexes.put(resultSet.getString("indexname"), resultSet.getString("indexdef"));
        });
    assertThat(indexes)
        .containsKeys(
            "game_rounds_pkey",
            "uq_game_rounds_player_game_idempotency",
            "uq_game_rounds_active_round",
            "idx_game_rounds_sweeper_due",
            "idx_game_rounds_stale_initiated",
            "idx_game_rounds_player_game_created");
    assertThat(indexes.get("uq_game_rounds_player_game_idempotency"))
        .contains("UNIQUE")
        .contains("(player_id, game_id, client_idempotency_key)");
    assertThat(indexes.get("uq_game_rounds_active_round"))
        .contains("UNIQUE")
        .contains("(player_id, game_id)")
        .contains("WHERE")
        .contains("'INITIATED'")
        .contains("'WAGER_UNKNOWN'")
        .contains("'PAYOUT_PENDING'");
    assertThat(indexes.get("idx_game_rounds_sweeper_due"))
        .contains("(next_retry_at, locked_until, id)")
        .contains("WHERE")
        .contains("'WAGER_UNKNOWN'")
        .contains("'PAYOUT_PENDING'");
    assertThat(indexes.get("idx_game_rounds_stale_initiated"))
        .contains("(locked_until, id)")
        .contains("WHERE")
        .contains("'INITIATED'");
    assertThat(indexes.get("idx_game_rounds_player_game_created"))
        .contains("(player_id, game_id, created_at DESC)");

    List<String> constraints =
        jdbcTemplate.queryForList(
            "SELECT conname FROM pg_constraint WHERE conrelid = 'public.game_rounds'::regclass",
            String.class);
    assertThat(constraints)
        .contains(
            "game_rounds_pkey",
            "game_rounds_game_id_check",
            "game_rounds_status_check",
            "ck_game_rounds_bet_positive",
            "ck_game_rounds_total_win_non_negative",
            "ck_game_rounds_balance_after_wager_non_negative",
            "ck_game_rounds_balance_after_payout_non_negative",
            "ck_game_rounds_steps_array",
            "ck_game_rounds_next_retry_at_required",
            "ck_game_rounds_next_retry_at_cleared",
            "ck_game_rounds_lease_all_or_nothing",
            "ck_game_rounds_initiated_inflight_marker");
  }

  @Test
  @DisplayName("Idempotency and positive-allowlist active-round indexes enforce uniqueness")
  void idempotencyAndActiveRoundIndexes() {
    UUID player = UUID.randomUUID();
    UUID firstId = insertInitiated(player, "classic-3reel", "idem-key-0001");

    assertThatThrownBy(() -> insertInitiated(player, "classic-3reel", "idem-key-0001"))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() -> insertInitiated(player, "classic-3reel", "idem-key-0002"))
        .isInstanceOf(DataIntegrityViolationException.class);

    jdbcTemplate.update(
        "UPDATE game_rounds SET status = 'SETTLED', locked_until = NULL, lease_owner = NULL, lease_token = NULL, total_win_minor = 0, balance_after_wager_minor = 100, balance_after_payout_minor = 100, settled_at = ? WHERE id = ?",
        Timestamp.from(T0.plusSeconds(1)),
        firstId);

    UUID secondId = insertInitiated(player, "classic-3reel", "idem-key-0002");
    assertThat(secondId).isNotEqualTo(firstId);
  }

  @Test
  @DisplayName("Check constraints reject invalid states, money, and lease markers")
  void checkConstraintsRejectInvalidRows() {
    assertRejected(() -> insertRaw("classic-3reel", "AWAITING_ACTION", 100, 100, "", ""));
    assertRejected(() -> insertRaw("Classic-3Reel", "SETTLED", 100, 100, "", ""));
    assertRejected(() -> insertRaw("classic-3reel", "INITIATED", 100, 100, "", ""));
    assertRejected(() ->
        insertRaw(
            "classic-3reel",
            "SETTLED",
            100,
            100,
            "locked_until, lease_owner, lease_token",
            "CURRENT_TIMESTAMP, 'owner', NULL"));
    assertRejected(() -> insertRaw("classic-3reel", "WAGER_UNKNOWN", 100, 100, "", ""));
    assertRejected(() ->
        insertRaw("classic-3reel", "SETTLED", 100, 100, "next_retry_at", "CURRENT_TIMESTAMP"));
    assertRejected(() -> insertRaw("classic-3reel", "SETTLED", 100, 100, "total_win_minor", "-1"));
    assertRejected(
        () -> insertRaw("classic-3reel", "SETTLED", 100, 100, "balance_after_wager_minor", "-1"));
    assertRejected(
        () -> insertRaw("classic-3reel", "SETTLED", 100, 100, "balance_after_payout_minor", "-1"));
    assertRejected(
        () -> insertRaw("classic-3reel", "SETTLED", 100, 100, "steps", "CAST('{}' AS jsonb)"));
    assertRejected(() -> insertRaw("classic-3reel", "SETTLED", 0, 100, "", ""));
    assertRejected(() -> insertRaw("classic-3reel", "SETTLED", 100, 0, "", ""));

    // Valid sweeper-managed row (next_retry_at required and present) is accepted.
    insertRaw("classic-3reel", "WAGER_UNKNOWN", 100, 1_000, "next_retry_at", "CURRENT_TIMESTAMP");
  }

  private static void assertRejected(Runnable insert) {
    assertThatThrownBy(insert::run).isInstanceOf(DataIntegrityViolationException.class);
  }

  private UUID insertInitiated(UUID playerId, String gameId, String idempotencyKey) {
    UUID id = UUID.randomUUID();
    jdbcTemplate.update(
        """
        INSERT INTO game_rounds (
            id, player_id, game_id, client_idempotency_key, request_hash, status,
            coin_value_minor, total_bet_minor, locked_until, lease_owner, lease_token,
            created_at, updated_at)
        VALUES (?, ?, ?, ?, ?, 'INITIATED', 100, 100, ?, 'handler-1', ?, ?, ?)
        """,
        id,
        playerId,
        gameId,
        idempotencyKey,
        HASH,
        Timestamp.from(T0.plusSeconds(120)),
        UUID.randomUUID(),
        Timestamp.from(T0),
        Timestamp.from(T0));
    return id;
  }

  private void insertRaw(
      String gameId,
      String status,
      long coinValueMinor,
      long totalBetMinor,
      String extraColumns,
      String extraValues) {
    StringBuilder sql =
        new StringBuilder(
            "INSERT INTO game_rounds (id, player_id, game_id, client_idempotency_key,"
                + " request_hash, status, coin_value_minor, total_bet_minor, created_at,"
                + " updated_at");
    if (!extraColumns.isEmpty()) {
      sql.append(", ").append(extraColumns);
    }
    sql.append(") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?");
    if (!extraValues.isEmpty()) {
      sql.append(", ").append(extraValues);
    }
    sql.append(")");
    List<Object> args = new ArrayList<>();
    args.add(UUID.randomUUID());
    args.add(UUID.randomUUID());
    args.add(gameId);
    args.add("key-" + UUID.randomUUID());
    args.add(HASH);
    args.add(status);
    args.add(coinValueMinor);
    args.add(totalBetMinor);
    args.add(Timestamp.from(T0));
    args.add(Timestamp.from(T0));
    jdbcTemplate.update(sql.toString(), args.toArray());
  }
}
