package com.gnovoab.casino.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.WalletRepository;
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
@DisplayName("Flyway V3 Wallet Game Contract Migration Tests (TM-L4, AC-WG-4)")
class V3WalletGameContractMigrationIntegrationTest {

  private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");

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
                "migration@example.com",
                "migration_user",
                "$2a$10$dummyhashfortestingonly123456789012345678901234567890",
                PlayerStatus.ACTIVE,
                clock.instant()));
    Wallet wallet =
        walletRepository.saveAndFlush(
            new Wallet(
                UUID.randomUUID(),
                player.getId(),
                new java.math.BigDecimal("100.00"),
                Wallet.CURRENCY_PLAY,
                NOW));
    walletId = wallet.getId();
  }

  @Test
  @DisplayName("Flyway applies V1 through V3 and records version 3 in schema history")
  void flywayAppliesV3() {
    String version =
        jdbcTemplate.queryForObject(
            "SELECT version FROM flyway_schema_history WHERE success = true ORDER BY installed_rank DESC LIMIT 1",
            String.class);
    assertThat(version).isEqualTo("3");
  }

  @Test
  @DisplayName("CHECK constraints reject invalid types and inconsistent game fields")
  void checkConstraintsEnforceLedgerShape() {
    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(), "BONUS", "1.00", "99.00", "key-bad-type", null, null, NOW))
        .isInstanceOf(DataIntegrityViolationException.class);

    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "WAGER",
                "2.50",
                "97.50",
                "key-wager-null-game",
                "round-1",
                null,
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);

    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "WAGER",
                "2.50",
                "97.50",
                "key-wager-null-ref",
                null,
                "classic-3reel",
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);

    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "DEPOSIT",
                "2.50",
                "97.50",
                "key-deposit-game",
                null,
                "classic-3reel",
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);

    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "WAGER",
                "2.50",
                "97.50",
                "key-wager-blank-ref",
                "   ",
                "classic-3reel",
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);

    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "WAGER",
                "2.50",
                "97.50",
                "key-wager-blank-game",
                "round-1",
                "   ",
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);

    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "PAYOUT",
                "12.50",
                "110.00",
                "key-payout-null-game",
                "round-1",
                null,
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);

    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "WITHDRAWAL",
                "5.00",
                "95.00",
                "key-withdrawal-game",
                "round-1",
                "classic-3reel",
                NOW))
        .isInstanceOf(DataIntegrityViolationException.class);

    insertLedger(
        UUID.randomUUID(), "WAGER", "2.50", "97.50", "key-valid", "round-1", "classic-3reel", NOW);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ledger_entries WHERE type = 'WAGER'", Integer.class))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("Partial unique index enforces permanent dedup for WAGER/PAYOUT only")
  void uniqueIndexDeduplicatesGameRowsButNotDeposits() {
    insertLedger(
        UUID.randomUUID(),
        "WAGER",
        "2.50",
        "97.50",
        "key-wager-1",
        "round-1",
        "classic-3reel",
        NOW);

    assertThatThrownBy(() ->
            insertLedger(
                UUID.randomUUID(),
                "WAGER",
                "2.50",
                "97.50",
                "key-wager-2",
                "round-1",
                "classic-3reel",
                NOW.plusSeconds(1)))
        .isInstanceOf(DataIntegrityViolationException.class);

    // A different type under the same external reference is allowed (WAGER + PAYOUT pair).
    insertLedger(
        UUID.randomUUID(),
        "PAYOUT",
        "12.50",
        "110.00",
        "key-payout-1",
        "round-1",
        "classic-3reel",
        NOW.plusSeconds(2));

    // DEPOSIT/WITHDRAWAL rows are excluded from the partial index, preserving V2 semantics:
    // the same Idempotency-Key may be reused after 24h to append a second ledger row.
    insertLedger(
        UUID.randomUUID(), "DEPOSIT", "10.00", "110.00", "shared-deposit-key", null, null, NOW);
    insertLedger(
        UUID.randomUUID(),
        "DEPOSIT",
        "10.00",
        "120.00",
        "shared-deposit-key",
        null,
        null,
        NOW.plusSeconds(86401));
    insertLedger(
        UUID.randomUUID(), "WITHDRAWAL", "5.00", "115.00", "shared-withdraw-key", null, null, NOW);
    insertLedger(
        UUID.randomUUID(),
        "WITHDRAWAL",
        "5.00",
        "110.00",
        "shared-withdraw-key",
        null,
        null,
        NOW.plusSeconds(86401));

    Integer rows =
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM ledger_entries WHERE idempotency_key IN ('shared-deposit-key','shared-withdraw-key')",
            Integer.class);
    assertThat(rows).isEqualTo(4);
    Integer nullGameRows =
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM ledger_entries WHERE type IN ('DEPOSIT','WITHDRAWAL') AND game_id IS NULL AND external_reference_id IS NULL",
            Integer.class);
    assertThat(nullGameRows).isEqualTo(4);
  }

  private void insertLedger(
      UUID id,
      String type,
      String amount,
      String balanceAfter,
      String idempotencyKey,
      @org.jspecify.annotations.Nullable String externalReferenceId,
      @org.jspecify.annotations.Nullable String gameId,
      Instant createdAt) {
    jdbcTemplate.update(
        "INSERT INTO ledger_entries (id, wallet_id, type, amount, balance_after, idempotency_key, external_reference_id, game_id, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
        id,
        walletId,
        type,
        new java.math.BigDecimal(amount),
        new java.math.BigDecimal(balanceAfter),
        idempotencyKey,
        externalReferenceId,
        gameId,
        java.sql.Timestamp.from(createdAt));
  }
}
