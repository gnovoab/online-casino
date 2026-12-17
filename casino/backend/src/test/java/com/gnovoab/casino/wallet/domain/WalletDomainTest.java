package com.gnovoab.casino.wallet.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Wallet & Ledger Domain Invariants (S0-A, TM-L4)")
class WalletDomainTest {

  private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");

  @Test
  @DisplayName("applyDebit and applyCredit keep scale-2 non-negative balance and bump updatedAt")
  void debitAndCreditUpdateBalanceAtomically() {
    Wallet wallet =
        new Wallet(
            UUID.randomUUID(),
            UUID.randomUUID(),
            new BigDecimal("100.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);

    wallet.applyDebit(new BigDecimal("2.50"), NOW);
    assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("97.50"));
    assertThat(wallet.getBalance().scale()).isEqualTo(2);
    assertThat(wallet.getUpdatedAt()).isEqualTo(NOW);

    Instant later = NOW.plusSeconds(1);
    wallet.applyCredit(new BigDecimal("12.50"), later);
    assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("110.00"));
    assertThat(wallet.getUpdatedAt()).isEqualTo(later);
  }

  @Test
  @DisplayName("applyDebit refuses to overdraw the wallet below zero")
  void debitRejectsInsufficientBalance() {
    Wallet wallet =
        new Wallet(
            UUID.randomUUID(),
            UUID.randomUUID(),
            new BigDecimal("1.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);

    assertThatThrownBy(() -> wallet.applyDebit(new BigDecimal("2.50"), NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Insufficient balance");
    assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("1.00"));
  }

  @Test
  @DisplayName("Debit and credit reject zero or negative amounts")
  void nonPositiveAmountsRejected() {
    Wallet wallet =
        new Wallet(
            UUID.randomUUID(),
            UUID.randomUUID(),
            new BigDecimal("10.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);

    for (BigDecimal bad : new BigDecimal[] {BigDecimal.ZERO, new BigDecimal("-1.00")}) {
      assertThatThrownBy(() -> wallet.applyDebit(bad, NOW))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("positive");
      assertThatThrownBy(() -> wallet.applyCredit(bad, NOW))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("positive");
      assertThatThrownBy(() -> wallet.applyDeposit(bad, NOW))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("positive");
    }
  }

  @Test
  @DisplayName("Game ledger entry exposes gameId/externalReferenceId in the transaction response")
  void gameLedgerEntryMapsToResponse() {
    UUID transactionId = UUID.randomUUID();
    UUID walletId = UUID.randomUUID();
    LedgerEntry entry =
        new LedgerEntry(
            transactionId,
            walletId,
            TransactionType.WAGER,
            new BigDecimal("2.50"),
            new BigDecimal("97.50"),
            "wager:round-001",
            "round-001",
            "classic-3reel",
            NOW);

    assertThat(entry.getType()).isEqualTo(TransactionType.WAGER);
    assertThat(entry.getExternalReferenceId()).isEqualTo("round-001");
    assertThat(entry.getGameId()).isEqualTo("classic-3reel");
    WalletTransactionResponse response = WalletTransactionResponse.fromLedgerEntry(entry);
    assertThat(response.transactionId()).isEqualTo(transactionId);
    assertThat(response.walletId()).isEqualTo(walletId);
    assertThat(response.type()).isEqualTo(TransactionType.WAGER);
    assertThat(response.amount()).isEqualByComparingTo(new BigDecimal("2.50"));
    assertThat(response.balanceAfter()).isEqualByComparingTo(new BigDecimal("97.50"));
    assertThat(response.externalReferenceId()).isEqualTo("round-001");
    assertThat(response.gameId()).isEqualTo("classic-3reel");
    assertThat(response.createdAt()).isEqualTo(NOW);
  }

  @Test
  @DisplayName("WalletProperties defaults null caps and non-positive window hours")
  void walletPropertiesDefaults() {
    var defaults = new com.gnovoab.casino.wallet.config.WalletProperties(null, null, 0L, null);
    assertThat(defaults.maxWagerAmount()).isEqualByComparingTo("10000.00");
    assertThat(defaults.maxPayoutAmount()).isEqualByComparingTo("1000000.00");
    assertThat(defaults.selfExcludedPayoutWindowHours()).isEqualTo(48L);
    assertThat(defaults.highMultiplierThreshold()).isEqualByComparingTo("1000");
    var custom =
        new com.gnovoab.casino.wallet.config.WalletProperties(
            new BigDecimal("1000.00"), new BigDecimal("250000.00"), 24L, new BigDecimal("50"));
    assertThat(custom.maxWagerAmount()).isEqualByComparingTo("1000.00");
    assertThat(custom.maxPayoutAmount()).isEqualByComparingTo("250000.00");
    assertThat(custom.selfExcludedPayoutWindowHours()).isEqualTo(24L);
    assertThat(custom.highMultiplierThreshold()).isEqualByComparingTo("50");
    assertThatThrownBy(() ->
            new com.gnovoab.casino.wallet.config.WalletProperties(
                new BigDecimal("10000.00"), new BigDecimal("1000000.00"), 48L, BigDecimal.ZERO))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("highMultiplierThreshold");
  }
}
