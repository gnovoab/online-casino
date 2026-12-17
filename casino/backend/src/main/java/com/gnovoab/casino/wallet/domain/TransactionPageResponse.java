package com.gnovoab.casino.wallet.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(description = "Paginated list of wallet ledger transactions")
public record TransactionPageResponse(
    @Schema(description = "Transactions ordered newest-first")
        List<WalletTransactionResponse> items,
    @Schema(description = "Zero-based page index", example = "0") int page,
    @Schema(description = "Requested page size", example = "20") int pageSize,
    @Schema(description = "Total matching items", example = "5") long totalItems,
    @Schema(description = "Total pages", example = "1") int totalPages) {

  public static TransactionPageResponse of(
      List<LedgerEntry> entries, int page, int pageSize, long totalItems, int totalPages) {
    return new TransactionPageResponse(
        entries.stream().map(WalletTransactionResponse::fromLedgerEntry).toList(),
        page,
        pageSize,
        totalItems,
        totalPages);
  }
}
