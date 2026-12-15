package com.gnovoab.casino.wallet.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "Applied wallet transaction (also returned verbatim on idempotent replay)")
public record WalletTransactionResponse(
    @Schema(description = "Ledger entry identifier", format = "uuid") UUID transactionId,
    @Schema(description = "Wallet identifier", format = "uuid") UUID walletId,
    @Schema(description = "Transaction type") TransactionType type,
    @Schema(description = "Transaction amount, scale 2", example = "250.00", format = "decimal")
        BigDecimal amount,
    @Schema(
            description = "Balance after this transaction, scale 2",
            example = "350.00",
            format = "decimal")
        BigDecimal balanceAfter,
    @Schema(description = "Transaction timestamp (UTC)", format = "date-time") Instant createdAt) {

  public static WalletTransactionResponse fromLedgerEntry(LedgerEntry entry) {
    return new WalletTransactionResponse(
        entry.getId(),
        entry.getWalletId(),
        entry.getType(),
        entry.getAmount(),
        entry.getBalanceAfter(),
        entry.getCreatedAt());
  }
}
