package com.gnovoab.casino.wallet.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;

@Schema(description = "Game service refund request (ADR-007)")
public record InternalRefundRequest(
    @Schema(description = "Refund amount, scale <= 2, >= 0.01", example = "2.50")
        @NotNull
        @DecimalMin(value = "0.01", message = "amount must be at least 0.01")
        @Digits(integer = 17, fraction = 2, message = "amount must have at most 2 decimal places")
        BigDecimal amount,
    @Schema(description = "Lowercase kebab-case game identifier", example = "virtual-football")
        @NotNull
        @Pattern(
            regexp = "^[a-z0-9][a-z0-9-]{0,63}$",
            message = "gameId must be lowercase kebab-case, 1-64 chars")
        String gameId,
    @Schema(
            description = "Stable game-side round or bet identifier",
            example = "0193c9e0-7c4b-7a10-9f11-2a3b4c5d6e7f")
        @NotNull
        @Pattern(
            regexp = "^[A-Za-z0-9._:/-]{1,128}$",
            message = "externalReferenceId must match ^[A-Za-z0-9._:/-]{1,128}$")
        String externalReferenceId,
    @Schema(description = "Refund reason", example = "VOID") @NotNull RefundReason reason) {}
