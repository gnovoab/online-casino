package com.gnovoab.casino.player.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

@Schema(
    description =
        "Issued RS256 access token; rotating refresh token is delivered via __Secure-casino_rt"
            + " HttpOnly cookie")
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
            description = "Previous successful login timestamp (UTC, null on first login)",
            example = "2026-12-10T21:45:00Z",
            nullable = true)
        @Nullable Instant lastLoginAt) {}
