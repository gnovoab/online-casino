package com.gnovoab.casino.player.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "Public player profile returned on registration and profile lookup")
public record PlayerProfileResponse(
    @Schema(
            description = "Unique player identifier",
            example = "8f9c2a1b-4c5d-4e6f-9a0b-1c2d3e4f5a6b",
            format = "uuid")
        UUID playerId,
    @Schema(
            description = "Registered email address",
            example = "player1@example.com",
            format = "email")
        String email,
    @Schema(description = "Unique username", example = "lucky_player") String username,
    @Schema(description = "Player first name", example = "Jane") String firstName,
    @Schema(description = "Player last name", example = "Doe") String lastName,
    @Schema(description = "Current player account status") PlayerStatus status,
    @Schema(
            description = "Account creation timestamp (UTC)",
            example = "2026-12-11T10:15:00Z",
            format = "date-time")
        Instant createdAt) {

  public static PlayerProfileResponse fromPlayer(Player player) {
    return new PlayerProfileResponse(
        player.getId(),
        player.getEmail(),
        player.getUsername(),
        player.getFirstName(),
        player.getLastName(),
        player.getStatus(),
        player.getCreatedAt());
  }
}
