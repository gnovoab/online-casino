package com.gnovoab.casino.lobby.controller;

import com.gnovoab.casino.lobby.domain.GameCatalogResponse;
import com.gnovoab.casino.lobby.domain.GameCategory;
import com.gnovoab.casino.lobby.service.LobbyService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/lobby")
@Tag(name = "Lobby", description = "Public site game catalog (no authentication required)")
public class LobbyController {

  private final LobbyService lobbyService;

  public LobbyController(LobbyService lobbyService) {
    this.lobbyService = lobbyService;
  }

  @GetMapping("/games")
  @SecurityRequirements
  @Operation(
      operationId = "listLobbyGames",
      summary = "List public casino and virtual-sports game catalog",
      description =
          "Publicly accessible endpoint returning all games and their availability status for"
              + " both Guests and Logged-In Players (AC-SITE-1, AC-SITE-1b). classic-3reel is"
              + " AVAILABLE with its nullable launchPath; all other games are COMING_SOON with"
              + " launchPath null.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Game catalog returned"),
    @ApiResponse(responseCode = "400", description = "Invalid category filter")
  })
  public ResponseEntity<GameCatalogResponse> listGames(
      @Parameter(
              name = "category",
              in = ParameterIn.QUERY,
              required = false,
              description = "Optional category filter",
              schema = @Schema(implementation = GameCategory.class))
          @RequestParam(name = "category", required = false)
          @Nullable String category) {
    return ResponseEntity.ok(lobbyService.listGames(category));
  }
}
