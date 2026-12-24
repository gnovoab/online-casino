package com.gnovoab.virtualsports.football.sportsbook.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@DisplayName("Settlement outbox single-row-per-bet invariant on PostgreSQL")
class SettlementOutboxSingleRefundIntegrationTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");
  private static final UUID SELECTION_ID = UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444");
  private static final String TRACEPARENT =
      "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  private JdbcClient jdbc;
  private SettlementService service;

  @BeforeEach
  void setUp() {
    Flyway.configure()
        .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
        .cleanDisabled(false)
        .load()
        .clean();
    Flyway.configure()
        .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
        .load()
        .migrate();
    jdbc =
        JdbcClient.create(
            new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
    service = new SettlementService(new SettlementOutboxRepository(jdbc));
  }

  @Test
  @DisplayName(
      "randomized repeated payout/refund attempts leave exactly one first-wins row per bet with"
          + " deterministic idempotency keys")
  void repeatedPayoutAndRefundAttemptsKeepExactlyOneRowPerBet() {
    List<UUID> betIds = seedBets(20);
    Random random = new Random(20261222L);
    Map<UUID, FirstAttempt> firstAttempts = new LinkedHashMap<>();
    for (int i = 0; i < betIds.size(); i++) {
      UUID betId = betIds.get(i);
      UUID playerId = playerId(betId);
      boolean payout = i % 2 == 0;
      BigDecimal amount = payout ? new BigDecimal("5.25") : new BigDecimal("2.50");
      RefundReason reason = i % 4 == 1 ? RefundReason.VOID : RefundReason.REJECTED_WAGER;
      WalletCallContext context = new WalletCallContext("corr-first-" + i, TRACEPARENT, null);
      boolean accepted =
          payout
              ? service.enqueuePayout(betId, playerId, amount, context, NOW)
              : service.enqueueRefund(betId, playerId, amount, reason, context, NOW);
      assertThat(accepted).isTrue();
      firstAttempts.put(betId, new FirstAttempt(payout, playerId, amount, payout ? null : reason));
    }
    for (int step = 0; step < 120; step++) {
      UUID betId = betIds.get(random.nextInt(betIds.size()));
      boolean payout = random.nextBoolean();
      BigDecimal amount = BigDecimal.valueOf(100 + random.nextInt(900), 2);
      RefundReason reason = random.nextBoolean() ? RefundReason.VOID : RefundReason.REJECTED_WAGER;
      WalletCallContext context = new WalletCallContext("corr-repeat-" + step, TRACEPARENT, null);
      boolean accepted =
          payout
              ? service.enqueuePayout(betId, UUID.randomUUID(), amount, context, NOW)
              : service.enqueueRefund(betId, UUID.randomUUID(), amount, reason, context, NOW);
      assertThat(accepted).isFalse();
    }

    assertThat(jdbc.sql("SELECT count(*) FROM settlement_outbox").query(Integer.class).single())
        .isEqualTo(20);
    for (UUID betId : betIds) {
      FirstAttempt expected = Objects.requireNonNull(firstAttempts.get(betId));
      StoredRow row =
          jdbc.sql(
                  "SELECT operation, refund_reason, amount::text AS amount, idempotency_key,"
                      + " player_id FROM settlement_outbox WHERE bet_id = :betId")
              .param("betId", betId)
              .query((rs, rowNum) ->
                  new StoredRow(
                      rs.getString("operation"),
                      rs.getString("refund_reason"),
                      rs.getString("amount"),
                      rs.getString("idempotency_key"),
                      rs.getObject("player_id", UUID.class)))
              .single();
      assertThat(row.playerId()).isEqualTo(expected.playerId());
      assertThat(row.amount()).isEqualTo(expected.amount().toPlainString());
      if (expected.payout()) {
        assertThat(row.operation()).isEqualTo("PAYOUT");
        assertThat(row.refundReason()).isNull();
        assertThat(row.idempotencyKey()).isEqualTo("payout:" + betId);
      } else {
        assertThat(row.operation()).isEqualTo("REFUND");
        assertThat(row.refundReason()).isEqualTo(Objects.requireNonNull(expected.reason()).name());
        assertThat(row.idempotencyKey()).isEqualTo("refund:" + betId);
      }
      Integer payoutRows =
          jdbc.sql(
                  "SELECT count(*) FROM settlement_outbox WHERE bet_id = :betId"
                      + " AND operation = 'PAYOUT'")
              .param("betId", betId)
              .query(Integer.class)
              .single();
      Integer refundRows =
          jdbc.sql(
                  "SELECT count(*) FROM settlement_outbox WHERE bet_id = :betId"
                      + " AND operation = 'REFUND'")
              .param("betId", betId)
              .query(Integer.class)
              .single();
      assertThat((payoutRows == null ? 0 : payoutRows) + (refundRows == null ? 0 : refundRows))
          .isEqualTo(1);
    }
  }

  @Test
  @DisplayName("check constraints and unique bet_id reject mismatched or duplicate outbox rows")
  void checkConstraintsAndUniqueBetIdRejectInvalidRows() {
    List<UUID> betIds = seedBets(1);
    UUID betId = betIds.get(0);
    UUID playerId = playerId(betId);
    assertThatThrownBy(() ->
            jdbc.sql(
                    "INSERT INTO settlement_outbox (id, bet_id, player_id, operation,"
                        + " refund_reason, amount, idempotency_key, status, attempt_count,"
                        + " next_attempt_at, created_at) VALUES (:id, :betId, :playerId,"
                        + " 'REFUND', NULL, 2.50, :key, 'PENDING', 0, :now, :now)")
                .param("id", UUID.randomUUID())
                .param("betId", betId)
                .param("playerId", playerId)
                .param("key", "refund:" + betId)
                .param("now", Timestamp.from(NOW))
                .update())
        .isInstanceOf(DataAccessException.class)
        .rootCause()
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23514"))
        .hasMessageContaining("\"settlement_outbox_check\"");
    assertThatThrownBy(() ->
            jdbc.sql(
                    "INSERT INTO settlement_outbox (id, bet_id, player_id, operation,"
                        + " refund_reason, amount, idempotency_key, status, attempt_count,"
                        + " next_attempt_at, created_at) VALUES (:id, :betId, :playerId,"
                        + " 'PAYOUT', 'VOID', 5.25, :key, 'PENDING', 0, :now, :now)")
                .param("id", UUID.randomUUID())
                .param("betId", betId)
                .param("playerId", playerId)
                .param("key", "payout:" + betId)
                .param("now", Timestamp.from(NOW))
                .update())
        .isInstanceOf(DataAccessException.class)
        .rootCause()
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23514"))
        .hasMessageContaining("\"settlement_outbox_check\"");

    assertThat(
            service.enqueueRefund(
                betId,
                playerId,
                new BigDecimal("2.50"),
                RefundReason.REJECTED_WAGER,
                WalletCallContext.empty(),
                NOW))
        .isTrue();
    assertThat(
            service.enqueuePayout(
                betId, playerId, new BigDecimal("5.25"), WalletCallContext.empty(), NOW))
        .isFalse();
    assertThat(
            service.enqueueRefund(
                betId,
                playerId,
                new BigDecimal("2.50"),
                RefundReason.VOID,
                WalletCallContext.empty(),
                NOW))
        .isFalse();
    assertThatThrownBy(() ->
            jdbc.sql(
                    "INSERT INTO settlement_outbox (id, bet_id, player_id, operation,"
                        + " refund_reason, amount, idempotency_key, status, attempt_count,"
                        + " next_attempt_at, created_at) VALUES (:id, :betId, :playerId,"
                        + " 'PAYOUT', NULL, 5.25, :key, 'PENDING', 0, :now, :now)")
                .param("id", UUID.randomUUID())
                .param("betId", betId)
                .param("playerId", playerId)
                .param("key", "payout:" + betId)
                .param("now", Timestamp.from(NOW))
                .update())
        .isInstanceOf(DataAccessException.class)
        .rootCause()
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23505"))
        .hasMessageContaining("\"settlement_outbox_bet_id_key\"");
    assertThat(jdbc.sql("SELECT count(*) FROM settlement_outbox").query(Integer.class).single())
        .isEqualTo(1);
  }

  private List<UUID> seedBets(int count) {
    jdbc.sql(
            "INSERT INTO matches (series_id, competition_id, competition_name, home_team,"
                + " away_team, kickoff_at, last_applied_sequence, quarantined, replay_state,"
                + " created_at, updated_at) VALUES ('vf-refund', 'league', 'League', 'Home',"
                + " 'Away', :kickoffAt, 2, false, 'NONE', :now, :now)")
        .param("kickoffAt", Timestamp.from(NOW.plusSeconds(3600)))
        .param("now", Timestamp.from(NOW))
        .update();
    jdbc.sql(
            "INSERT INTO market_selections (id, series_id, market_id, market_name, selection_code,"
                + " status, odds_value, odds_version, valid_until, last_feed_sequence, created_at,"
                + " updated_at) VALUES (:id, 'vf-refund', '1X2', 'Match Result', 'HOME', 'OPEN',"
                + " 2.10, 1, :validUntil, 2, :now, :now)")
        .param("id", SELECTION_ID)
        .param("validUntil", Timestamp.from(NOW.plusSeconds(300)))
        .param("now", Timestamp.from(NOW))
        .update();
    List<UUID> betIds = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      UUID betId = UUID.nameUUIDFromBytes(("bet-" + i).getBytes(StandardCharsets.UTF_8));
      betIds.add(betId);
      jdbc.sql(
              "INSERT INTO bets (id, player_id, series_id, selection_id, market_id, selection_code,"
                  + " stake, accepted_odds, odds_version, expected_odds, client_idempotency_key,"
                  + " request_hash, status, finalize_deadline, created_at, updated_at)"
                  + " VALUES (:id, :playerId, 'vf-refund', :selectionId, '1X2', 'HOME', 2.50,"
                  + " 2.10, 1, 2.10, :key, 'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb',"
                  + " 'OPEN', :deadline, :now, :now)")
          .param("id", betId)
          .param("playerId", playerId(betId))
          .param("selectionId", SELECTION_ID)
          .param("key", "key-" + i)
          .param("deadline", Timestamp.from(NOW.plusSeconds(30)))
          .param("now", Timestamp.from(NOW))
          .update();
    }
    return betIds;
  }

  private static UUID playerId(UUID betId) {
    return UUID.nameUUIDFromBytes(("player-" + betId).getBytes(StandardCharsets.UTF_8));
  }

  private record FirstAttempt(
      boolean payout, UUID playerId, BigDecimal amount, @Nullable RefundReason reason) {}

  private record StoredRow(
      String operation,
      @Nullable String refundReason,
      String amount,
      String idempotencyKey,
      UUID playerId) {}
}
