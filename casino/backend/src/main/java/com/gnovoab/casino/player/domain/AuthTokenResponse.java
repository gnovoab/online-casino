package com.gnovoab.casino.player.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

@Schema(description = "Issued RS256 access token and rotating opaque refresh token")
public record AuthTokenResponse(
    @Schema(
            description = "Short-lived RS256 signed JWT access token",
            example = "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9...")
        String accessToken,
    @Schema(
            description = "Token type",
            allowableValues = {"Bearer"},
            example = "Bearer")
        String tokenType,
    @Schema(description = "Access token lifetime in seconds", example = "900")
        long expiresInSeconds,
    @Schema(
            description = "Opaque rotating refresh token",
            example = "rt_01JFD3K8N2X9P4Q7V5W6Y8Z0A1B2C3D4")
        String refreshToken,
    @Schema(
            description = "Previous successful login timestamp (UTC, null on first login)",
            example = "2026-12-10T21:45:00Z",
            nullable = true)
        @Nullable Instant lastLoginAt) {}
