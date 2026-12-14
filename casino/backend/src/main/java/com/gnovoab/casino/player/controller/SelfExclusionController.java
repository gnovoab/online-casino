package com.gnovoab.casino.player.controller;

import com.gnovoab.casino.player.domain.SelfExclusionRequest;
import com.gnovoab.casino.player.domain.SelfExclusionResponse;
import com.gnovoab.casino.player.service.SelfExclusionService;
import com.gnovoab.casino.shared.config.OpenApiConfig;
import com.gnovoab.casino.shared.security.AuthenticatedPlayer;
import com.gnovoab.casino.shared.security.RefreshCookieSupport;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/players/me/self-exclusions")
@Tag(name = "Players", description = "Authenticated player self-service operations.")
public class SelfExclusionController {

  private final SelfExclusionService selfExclusionService;
  private final RefreshCookieSupport refreshCookieSupport;

  public SelfExclusionController(
      SelfExclusionService selfExclusionService, RefreshCookieSupport refreshCookieSupport) {
    this.selfExclusionService = selfExclusionService;
    this.refreshCookieSupport = refreshCookieSupport;
  }

  @PostMapping
  @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
  @Operation(
      operationId = "selfExcludePlayer",
      summary = "Self-exclude the authenticated player",
      description =
          "Irreversibly self-excludes the authenticated ACTIVE player, immediately revoking all"
              + " active sessions. No PATCH, PUT, or DELETE endpoints exist (AC-SE-7).")
  @ApiResponses({
    @ApiResponse(
        responseCode = "201",
        description = "Self-exclusion activated and all active sessions revoked",
        headers =
            @Header(
                name = HttpHeaders.SET_COOKIE,
                description = "Clears __Secure-casino_rt (Max-Age=0).",
                schema = @Schema(type = "string"))),
    @ApiResponse(responseCode = "400", description = "Validation error"),
    @ApiResponse(responseCode = "401", description = "Unauthorized or invalid current password"),
    @ApiResponse(responseCode = "403", description = "Player is already self-excluded"),
    @ApiResponse(responseCode = "429", description = "Rate limit exceeded")
  })
  public ResponseEntity<SelfExclusionResponse> selfExclude(
      @AuthenticationPrincipal AuthenticatedPlayer principal,
      @Valid @RequestBody SelfExclusionRequest request) {
    SelfExclusionResponse response =
        selfExclusionService.selfExclude(principal.playerId(), request);
    return ResponseEntity.status(HttpStatus.CREATED)
        .header(HttpHeaders.SET_COOKIE, refreshCookieSupport.clearRefreshCookie().toString())
        .body(response);
  }
}
