package com.gnovoab.casino.player.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Refresh token submission for token rotation or logout")
public record RefreshTokenRequest(
    @Schema(
            description = "Opaque refresh token issued at login or previous refresh",
            example = "rt_01JFD3K8N2X9P4Q7V5W6Y8Z0A1B2C3D4",
            minLength = 32,
            maxLength = 256)
        @NotBlank
        @Size(min = 32, max = 256)
        String refreshToken) {}
