package com.gnovoab.casino.player.controller;

import com.gnovoab.casino.player.domain.PlayerProfileResponse;
import com.gnovoab.casino.player.service.PlayerProfileService;
import com.gnovoab.casino.shared.config.OpenApiConfig;
import com.gnovoab.casino.shared.security.AuthenticatedPlayer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/players/me")
@Tag(name = "Players", description = "Authenticated player profile")
public class PlayerProfileController {

  private final PlayerProfileService playerProfileService;

  public PlayerProfileController(PlayerProfileService playerProfileService) {
    this.playerProfileService = playerProfileService;
  }

  @GetMapping
  @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
  @Operation(
      operationId = "getCurrentPlayer",
      summary = "Get authenticated player profile",
      description =
          "Returns the authenticated ACTIVE player's profile exactly as defined by"
              + " PlayerProfileResponse (AC-SITE-2, AC-SITE-4). Unauthenticated callers receive"
              + " 401 and self-excluded callers receive 403.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Current player profile"),
    @ApiResponse(responseCode = "401", description = "Missing, invalid, or expired credentials"),
    @ApiResponse(responseCode = "403", description = "Account is blocked due to self-exclusion")
  })
  public ResponseEntity<PlayerProfileResponse> getCurrentPlayer(
      @AuthenticationPrincipal @Nullable AuthenticatedPlayer principal) {
    return ResponseEntity.ok(
        playerProfileService.getProfile(principal != null ? principal.playerId() : null));
  }
}
