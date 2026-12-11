package com.gnovoab.casino.player.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Player login credentials (email or username plus password)")
public record LoginRequest(
    @Schema(
            description = "Registered email address or username",
            example = "lucky_player",
            minLength = 3,
            maxLength = 254)
        @NotBlank
        @Size(min = 3, max = 254)
        String identifier,
    @Schema(
            description = "Player password",
            example = "StrongPass123!",
            format = "password",
            minLength = 8,
            maxLength = 128)
        @NotBlank
        @Size(min = 8, max = 128)
        String password) {}
