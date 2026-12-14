package com.gnovoab.casino.player.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

@Schema(description = "Activated self-exclusion summary")
public record SelfExclusionResponse(
    @Schema(description = "Unique identifier of the self-exclusion record") UUID selfExclusionId,
    @Schema(description = "Self-exclusion duration") SelfExclusionDuration duration,
    @Schema(
            description = "UTC timestamp when self-exclusion started",
            example = "2026-12-11T10:35:00Z")
        Instant startsAt,
    @Schema(
            description = "Null for PERMANENT self-exclusion.",
            example = "2027-06-11T10:35:00Z",
            nullable = true)
        @Nullable Instant expiresAt) {}
