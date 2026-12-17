package com.gnovoab.casino.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {"casino.rate-limit.enabled=false"})
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("Flyway V4 Wallet Refund Contract Migration Tests (ADR-007, D1/D2)")
class V4WalletRefundContractMigrationIntegrationTest {

  private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private WalletRepository walletRepository;
  @Autowired private Clock clock;

  private UUID walletId;

  @BeforeEach
  void setUp() {
    jdbcTemplate.update("DELETE FROM ledger_entries");
    jdbcTemplate.update("DELETE FROM idempotency_records");
    walletRepository.deleteAll();
    playerRepository.deleteAll();

    Player player =
        playerRepository.saveAndFlush(
            new Player(
                UUID.randomUUID(),
                "Jane",
                "Doe",
                LocalDate.of(1992, 5, 14),
                "10 Downing Street",
                "London",
                "SW1A 2AA",
                "GB",
                "refund-migration@example.com",
                "refund_migration_user",
                "$2a$10$dummyhashfortestingonly123456789012345678901234567890",
                PlayerStatus.ACTIVE,
                clock.instant()));
    Wallet wallet =
        walletRepository.saveAndFlush(
            new Wallet(
                UUID.randomUUID(),
                player.getId(),
                new BigDecimal("100.00"),
                Wallet.CURRENCY_PLAY,
                NOW));
    walletId = wallet.getId();
  }

  @Test
  @DisplayName("Flyway applies V4 as latest and preserves V1-V3 schema history")
  void flywayAppliesV4() {
    String version =
        jdbcTemplate.queryForObject(
            "SELECT version FROM flyway_schema_history WHERE success = true ORDER BY installed_rank DESC LIMIT 1",
            String.class);
    assertThat(version).isEqualTo("4");
    Integer v3Count =
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '3' AND success = true",
            Integer.class);
    assertThat(v3Count).isEqualTo(1);
  }

  @Test
  @DisplayName("V4 CHECKs require valid non-null refund_reason only for REFUND rows")
  void refundReasonChecksEnforced() {
    insertLedger(
        UUID.randomUUID(),
        "REFUND",
        "2.50",
        "102.50",
        "key-refund-void",
        "r-void",
        "classic-3reel",
        "VOID",
        NOW);
    insertLedger(
        UUID.randomUUID(),
        "REFUND",
        "2.50",
        "102.50",
        "key-refund-rej",
        "r-rej",
        "classic-3reel",
        "REJECTED_WAGER",
        NOW);
    insertLedger(
        UUID.randomUUID(),
        "WAGER",
        "2.50",
        "97.50",
        "key-wager",
        "r-wager",
        "classic-3reel",
        null,
        NOW);
    insertLedger(
        UUID.randomUUID(),
        "PAYOUT",
        "12.50",
        "110.00",
        "key-payout",
        "r-payout",
        "classic-3reel",
        null,
        NOW);
    insertLedger(
        UUID.randomUUID(), "DEPOSIT", "10.00", "110.00", "key-deposit", null, null, null, NOW);
    insertLedger(
        UUID.randomUUID(), "WITHDRAWAL", "5.00", "105.00", "key-withdrawal", null, null, null, NOW);

    assertThat(countRows()).isEqualTo(6);

    // REFUND with NULL reason must fail (game_fields explicit IS NOT NULL guard).
    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "REFUND",
                "2.50",
                "102.50",
                "key-refund-null",
                "r-null",
                "classic-3reel",
                null,
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);
    // REFUND with non-enum reason must fail.
    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "REFUND",
                "2.50",
                "102.50",
                "key-refund-bad",
                "r-bad",
                "classic-3reel",
                "BONUS",
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);
    // Non-REFUND types must not carry refund_reason.
    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "WAGER",
                "2.50",
                "97.50",
                "key-wager-r",
                "r-wager-r",
                "classic-3reel",
                "VOID",
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "PAYOUT",
                "12.50",
                "110.00",
                "key-payout-r",
                "r-payout-r",
                "classic-3reel",
                "REJECTED_WAGER",
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "DEPOSIT",
                "10.00",
                "110.00",
                "key-deposit-r",
                null,
                null,
                "VOID",
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "WITHDRAWAL",
                "5.00",
                "105.00",
                "key-withdrawal-r",
                null,
                null,
                "VOID",
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);
    // Unknown type is rejected by the additive superset type CHECK.
    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "VOID",
                "2.50",
                "102.50",
                "key-void-type",
                "r-type",
                "classic-3reel",
                "VOID",
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);
    // REFUND requires external_reference_id and game_id.
    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "REFUND",
                "2.50",
                "102.50",
                "key-refund-noref",
                null,
                "classic-3reel",
                "VOID",
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "REFUND",
                "2.50",
                "102.50",
                "key-refund-nogame",
                "r-nogame",
                null,
                "VOID",
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  @DisplayName("PAYOUT/REFUND are mutually exclusive per reference while preserving WAGER+PAYOUT")
  void payoutRefundMutualExclusionAndDedup() {
    insertLedger(
        UUID.randomUUID(),
        "WAGER",
        "2.50",
        "97.50",
        "key-wager-p1",
        "ref-p1",
        "classic-3reel",
        null,
        NOW);
    insertLedger(
        UUID.randomUUID(),
        "PAYOUT",
        "12.50",
        "110.00",
        "key-payout-p1",
        "ref-p1",
        "classic-3reel",
        null,
        NOW);
    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "REFUND",
                "2.50",
                "112.50",
                "key-refund-p1",
                "ref-p1",
                "classic-3reel",
                "VOID",
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "PAYOUT",
                "10.00",
                "120.00",
                "key-payout-p1-dup",
                "ref-p1",
                "classic-3reel",
                null,
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);

    insertLedger(
        UUID.randomUUID(),
        "WAGER",
        "5.00",
        "95.00",
        "key-wager-p2",
        "ref-p2",
        "classic-3reel",
        null,
        NOW);
    insertLedger(
        UUID.randomUUID(),
        "REFUND",
        "5.00",
        "100.00",
        "key-refund-p2",
        "ref-p2",
        "classic-3reel",
        "REJECTED_WAGER",
        NOW);
    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "PAYOUT",
                "10.00",
                "110.00",
                "key-payout-p2",
                "ref-p2",
                "classic-3reel",
                null,
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "REFUND",
                "5.00",
                "105.00",
                "key-refund-p2-dup",
                "ref-p2",
                "classic-3reel",
                "VOID",
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);

    // Other references remain independent.
    insertLedger(
        UUID.randomUUID(),
        "WAGER",
        "1.00",
        "99.00",
        "key-wager-p3",
        "ref-p3",
        "classic-3reel",
        null,
        NOW);
    insertLedger(
        UUID.randomUUID(),
        "REFUND",
        "1.00",
        "100.00",
        "key-refund-p3",
        "ref-p3",
        "classic-3reel",
        "VOID",
        NOW);
    insertLedger(
        UUID.randomUUID(),
        "WAGER",
        "1.00",
        "99.00",
        "key-wager-p4",
        "ref-p4",
        "classic-3reel",
        null,
        NOW);
    insertLedger(
        UUID.randomUUID(),
        "PAYOUT",
        "2.00",
        "101.00",
        "key-payout-p4",
        "ref-p4",
        "classic-3reel",
        null,
        NOW);

    // DEPOSIT/WITHDRAWAL partial-index exclusion and expired-key semantics remain intact.
    insertLedger(
        UUID.randomUUID(), "DEPOSIT", "10.00", "110.00", "shared-key", null, null, null, NOW);
    insertLedger(
        UUID.randomUUID(),
        "DEPOSIT",
        "10.00",
        "120.00",
        "shared-key",
        null,
        null,
        null,
        NOW.plusSeconds(86401));
    assertThat(countRows()).isEqualTo(10);
  }

  private int countRows() {
    Integer count =
        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM ledger_entries", Integer.class);
    return count != null ? count : 0;
  }

  private void insertLedger(
      UUID id,
      String type,
      String amount,
      String balanceAfter,
      String idempotencyKey,
      @org.jspecify.annotations.Nullable String externalReferenceId,
      @org.jspecify.annotations.Nullable String gameId,
      @org.jspecify.annotations.Nullable String refundReason,
      Instant createdAt) {
    jdbcTemplate.update(
        "INSERT INTO ledger_entries (id, wallet_id, type, amount, balance_after, idempotency_key, external_reference_id, game_id, refund_reason, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        id,
        walletId,
        type,
        new BigDecimal(amount),
        new BigDecimal(balanceAfter),
        idempotencyKey,
        externalReferenceId,
        gameId,
        refundReason,
        java.sql.Timestamp.from(createdAt));
  }
}
