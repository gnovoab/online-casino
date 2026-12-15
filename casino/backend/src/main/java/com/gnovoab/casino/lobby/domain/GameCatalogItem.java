package com.gnovoab.casino.lobby.domain;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Single game in the public lobby catalog")
public record GameCatalogItem(
    @Schema(description = "Stable game identifier", example = "hi-low") String gameId,
    @Schema(description = "Display name", example = "Hi-Lo Card Game") String name,
    @Schema(description = "Game category") GameCategory category,
    @Schema(description = "Availability status; all Phase 1 games are COMING_SOON")
        GameAvailabilityStatus status,
    @Schema(
            description = "Short human-readable summary",
            example = "Guess whether the next card is higher or lower than the current card.")
        String description) {}
