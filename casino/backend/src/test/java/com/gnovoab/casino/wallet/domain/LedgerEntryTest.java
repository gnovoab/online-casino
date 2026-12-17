package com.gnovoab.casino.wallet.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("LedgerEntry game metadata extension (WI-S0-A, board #103)")
class LedgerEntryTest {

  private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");

  @Test
  @DisplayName("9-arg constructor exposes WAGER/PAYOUT externalReferenceId and gameId")
  void gameLedgerEntryExposesExternalReferenceAndGameId() {
    UUID id = UUID.randomUUID();
    UUID walletId = UUID.randomUUID();
    LedgerEntry wager =
        new LedgerEntry(
            id,
            walletId,
            TransactionType.WAGER,
            new BigDecimal("2.50"),
            new BigDecimal("97.50"),
            "key-wager",
            "round-1",
            "classic-3reel",
            NOW);

    assertThat(wager.getId()).isEqualTo(id);
    assertThat(wager.getWalletId()).isEqualTo(walletId);
    assertThat(wager.getType()).isEqualTo(TransactionType.WAGER);
    assertThat(wager.getAmount()).isEqualByComparingTo("2.50");
    assertThat(wager.getBalanceAfter()).isEqualByComparingTo("97.50");
    assertThat(wager.getIdempotencyKey()).isEqualTo("key-wager");
    assertThat(wager.getExternalReferenceId()).isEqualTo("round-1");
    assertThat(wager.getGameId()).isEqualTo("classic-3reel");
    assertThat(wager.getCreatedAt()).isEqualTo(NOW);

    LedgerEntry payout =
        new LedgerEntry(
            UUID.randomUUID(),
            walletId,
            TransactionType.PAYOUT,
            new BigDecimal("12.50"),
            new BigDecimal("110.00"),
            "key-payout",
            "round-1",
            "classic-3reel",
            NOW);
    assertThat(payout.getType()).isEqualTo(TransactionType.PAYOUT);
    assertThat(payout.getExternalReferenceId()).isEqualTo("round-1");
    assertThat(payout.getGameId()).isEqualTo("classic-3reel");
  }

  @Test
  @DisplayName("legacy 7-arg constructor keeps DEPOSIT/WITHDRAWAL game fields null")
  void legacyConstructorLeavesGameFieldsNull() {
    LedgerEntry deposit =
        new LedgerEntry(
            UUID.randomUUID(),
            UUID.randomUUID(),
            TransactionType.DEPOSIT,
            new BigDecimal("10.00"),
            new BigDecimal("110.00"),
            "key-deposit",
            NOW);

    assertThat(deposit.getType()).isEqualTo(TransactionType.DEPOSIT);
    assertThat(deposit.getExternalReferenceId()).isNull();
    assertThat(deposit.getGameId()).isNull();
  }
}
