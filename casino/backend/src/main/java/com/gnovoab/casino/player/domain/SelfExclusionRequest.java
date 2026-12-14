package com.gnovoab.casino.player.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(description = "Request to self-exclude the authenticated player")
public record SelfExclusionRequest(
    @Schema(description = "Self-exclusion duration") @NotNull SelfExclusionDuration duration,
    @Schema(
            description = "Player's current password for confirmation",
            example = "StrongPass123!",
            format = "password",
            minLength = 8,
            maxLength = 128)
        @NotBlank
        @Size(min = 8, max = 128)
        String currentPassword) {}
