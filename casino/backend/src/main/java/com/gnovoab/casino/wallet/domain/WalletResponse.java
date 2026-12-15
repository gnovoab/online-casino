package com.gnovoab.casino.wallet.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "Authenticated player's play-money wallet balance")
public record WalletResponse(
    @Schema(
            description = "Unique wallet identifier",
            example = "8f9c2a1b-4c5d-4e6f-9a0b-1c2d3e4f5a6b",
            format = "uuid")
        UUID walletId,
    @Schema(
            description = "Owning player identifier (always the JWT subject)",
            example = "8f9c2a1b-4c5d-4e6f-9a0b-1c2d3e4f5a6b",
            format = "uuid")
        UUID playerId,
    @Schema(
            description = "Play-money balance with exact 2-decimal scale (NUMERIC(19,2))",
            example = "250.00",
            format = "decimal",
            minimum = "0")
        BigDecimal balance,
    @Schema(
            description = "Currency code; Phase 1 is play-money only",
            allowableValues = {"PLAY"},
            example = "PLAY")
        String currency,
    @Schema(
            description = "Last wallet update timestamp (UTC)",
            example = "2026-12-11T10:20:00Z",
            format = "date-time")
        Instant updatedAt) {

  public static WalletResponse fromWallet(Wallet wallet) {
    return new WalletResponse(
        wallet.getId(),
        wallet.getPlayerId(),
        wallet.getBalance(),
        wallet.getCurrency(),
        wallet.getUpdatedAt());
  }
}
