package com.gnovoab.casino.wallet.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;

@Schema(description = "Play-money deposit/withdrawal amount")
public record WalletMutationRequest(
    @Schema(
            description = "Amount with at most 2 fractional digits, 1.00 to 10,000.00",
            example = "250.00",
            format = "decimal",
            minimum = "1.00",
            maximum = "10000.00")
        @NotNull
        @DecimalMin(value = "1.00", message = "amount must be at least 1.00")
        @DecimalMax(value = "10000.00", message = "amount must not exceed 10000.00")
        @Digits(integer = 17, fraction = 2, message = "amount must have at most 2 decimal places")
        BigDecimal amount) {}
