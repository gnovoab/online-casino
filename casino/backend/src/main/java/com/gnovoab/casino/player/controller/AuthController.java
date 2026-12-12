package com.gnovoab.casino.player.controller;

import com.gnovoab.casino.player.domain.AuthTokenResponse;
import com.gnovoab.casino.player.domain.LoginRequest;
import com.gnovoab.casino.player.domain.PlayerProfileResponse;
import com.gnovoab.casino.player.domain.RefreshTokenRequest;
import com.gnovoab.casino.player.domain.RegisterPlayerRequest;
import com.gnovoab.casino.player.service.AuthService;
import com.gnovoab.casino.player.service.RegistrationService;
import com.gnovoab.casino.shared.config.OpenApiConfig;
import com.gnovoab.casino.shared.security.AuthenticatedPlayer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/auth")
@Tag(name = "Auth", description = "Player registration and authentication")
public class AuthController {

  private final AuthService authService;
  private final RegistrationService registrationService;

  public AuthController(AuthService authService, RegistrationService registrationService) {
    this.authService = authService;
    this.registrationService = registrationService;
  }

  @PostMapping("/register")
  @SecurityRequirements
  @Operation(
      operationId = "registerPlayer",
      summary = "Register a new player account",
      description =
          "Validates applicant identity, enforces the 18+ age check, checks internal"
              + " self-exclusion and GAMSTOP (fail-closed), and on success creates an ACTIVE"
              + " player account with an automatically provisioned play-money wallet (0.00).")
  @ApiResponses({
    @ApiResponse(
        responseCode = "201",
        description = "Player registered (ACTIVE) and wallet provisioned"),
    @ApiResponse(responseCode = "400", description = "Validation error"),
    @ApiResponse(responseCode = "403", description = "Self-excluded or GAMSTOP excluded"),
    @ApiResponse(responseCode = "409", description = "Duplicate email or username"),
    @ApiResponse(responseCode = "422", description = "Applicant is under 18 years old"),
    @ApiResponse(responseCode = "429", description = "Rate limit exceeded"),
    @ApiResponse(responseCode = "503", description = "Compliance check unavailable")
  })
  public ResponseEntity<PlayerProfileResponse> register(
      @Valid @RequestBody RegisterPlayerRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED).body(registrationService.register(request));
  }

  @PostMapping("/login")
  @SecurityRequirements
  @Operation(
      operationId = "loginPlayer",
      summary = "Authenticate a player",
      description =
          "Validates credentials (email or username + password), enforces 5-attempt brute-force"
              + " lockout, runs internal self-exclusion and GAMSTOP checks (fail-closed), and"
              + " returns a short-lived RS256 JWT + rotating refresh token.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Authentication succeeded"),
    @ApiResponse(responseCode = "400", description = "Validation error"),
    @ApiResponse(responseCode = "401", description = "Invalid credentials"),
    @ApiResponse(responseCode = "403", description = "Self-excluded or GAMSTOP excluded"),
    @ApiResponse(responseCode = "423", description = "Account temporarily locked"),
    @ApiResponse(responseCode = "429", description = "Rate limit exceeded"),
    @ApiResponse(responseCode = "503", description = "Compliance check unavailable")
  })
  public ResponseEntity<AuthTokenResponse> login(@Valid @RequestBody LoginRequest request) {
    return ResponseEntity.ok(authService.login(request));
  }

  @PostMapping("/refresh")
  @SecurityRequirements
  @Operation(
      operationId = "refreshAuthToken",
      summary = "Rotate refresh token and issue a new access token",
      description =
          "Rotates a valid refresh token. Presenting a previously revoked token revokes all active"
              + " sessions for the player.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "New access and refresh tokens issued"),
    @ApiResponse(responseCode = "400", description = "Validation error"),
    @ApiResponse(responseCode = "401", description = "Invalid, expired, or reused refresh token"),
    @ApiResponse(responseCode = "403", description = "Self-excluded"),
    @ApiResponse(responseCode = "429", description = "Rate limit exceeded")
  })
  public ResponseEntity<AuthTokenResponse> refresh(
      @Valid @RequestBody RefreshTokenRequest request) {
    return ResponseEntity.ok(authService.refresh(request));
  }

  @PostMapping("/logout")
  @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
  @Operation(
      operationId = "logoutPlayer",
      summary = "Revoke refresh token and end session",
      description =
          "Revokes the submitted refresh token immediately. Idempotent if already revoked.")
  @ApiResponses({
    @ApiResponse(responseCode = "204", description = "Session revoked"),
    @ApiResponse(responseCode = "400", description = "Validation error"),
    @ApiResponse(responseCode = "401", description = "Missing, invalid, or expired credentials")
  })
  public ResponseEntity<Void> logout(
      @AuthenticationPrincipal AuthenticatedPlayer principal,
      @Valid @RequestBody RefreshTokenRequest request) {
    authService.logout(principal.playerId(), request);
    return ResponseEntity.noContent().build();
  }
}
