package com.gnovoab.casino.player.controller;

import com.gnovoab.casino.player.domain.AuthTokenResponse;
import com.gnovoab.casino.player.domain.LoginRequest;
import com.gnovoab.casino.player.domain.PlayerProfileResponse;
import com.gnovoab.casino.player.domain.RegisterPlayerRequest;
import com.gnovoab.casino.player.service.AuthService;
import com.gnovoab.casino.player.service.RegistrationService;
import com.gnovoab.casino.shared.config.OpenApiConfig;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.CookieAuthCsrfFilter;
import com.gnovoab.casino.shared.security.RefreshCookieSupport;
import com.gnovoab.casino.shared.web.AccountLoginRateLimiter;
import com.gnovoab.casino.shared.web.RateLimitFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/auth")
@Tag(
    name = "Auth",
    description =
        "Player registration and authentication. All /v1/auth/* responses emit"
            + " Cache-Control: no-store.")
public class AuthController {

  private final AuthService authService;
  private final RegistrationService registrationService;
  private final RefreshCookieSupport refreshCookieSupport;
  private final AccountLoginRateLimiter accountLoginRateLimiter;

  public AuthController(
      AuthService authService,
      RegistrationService registrationService,
      RefreshCookieSupport refreshCookieSupport,
      AccountLoginRateLimiter accountLoginRateLimiter) {
    this.authService = authService;
    this.registrationService = registrationService;
    this.refreshCookieSupport = refreshCookieSupport;
    this.accountLoginRateLimiter = accountLoginRateLimiter;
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
              + " lockout, runs internal self-exclusion and GAMSTOP checks (fail-closed), returns"
              + " a short-lived RS256 JWT access token in the JSON body, and sets a rotating"
              + " refresh token in a host-only __Secure-casino_rt HttpOnly cookie.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Authentication succeeded"),
    @ApiResponse(responseCode = "400", description = "Validation error"),
    @ApiResponse(responseCode = "401", description = "Invalid credentials"),
    @ApiResponse(responseCode = "403", description = "Self-excluded or GAMSTOP excluded"),
    @ApiResponse(responseCode = "423", description = "Account temporarily locked"),
    @ApiResponse(responseCode = "429", description = "Rate limit exceeded"),
    @ApiResponse(responseCode = "503", description = "Compliance check unavailable")
  })
  public ResponseEntity<AuthTokenResponse> login(
      @Valid @RequestBody LoginRequest request, HttpServletResponse response) {
    // Per-account limit (AC-NFR-1): on the validated identifier, before any DB/BCrypt work so
    // AC-LOG-9 timing parity is untouched. The per-IP limit already ran in RateLimitFilter.
    enforceAccountRateLimit(request.identifier(), response);
    AuthService.AuthSessionResult session = authService.login(request);
    return ResponseEntity.ok()
        .header(
            HttpHeaders.SET_COOKIE,
            refreshCookieSupport.createRefreshCookie(session.refreshToken()).toString())
        .body(session.tokenResponse());
  }

  private void enforceAccountRateLimit(String identifier, HttpServletResponse response) {
    AccountLoginRateLimiter.Decision decision = accountLoginRateLimiter.check(identifier);
    if (decision.remaining() < ipRemaining(response)) {
      response.setHeader(RateLimitFilter.HEADER_LIMIT, String.valueOf(decision.limit()));
      response.setHeader(RateLimitFilter.HEADER_REMAINING, String.valueOf(decision.remaining()));
      response.setHeader(RateLimitFilter.HEADER_RESET, String.valueOf(decision.resetSeconds()));
    }
    if (!decision.allowed()) {
      throw new CasinoException(
          HttpStatus.TOO_MANY_REQUESTS,
          "RATE_LIMIT_EXCEEDED",
          "Too Many Requests",
          "Rate limit exceeded. Please retry later.",
          decision.resetSeconds());
    }
  }

  private static int ipRemaining(HttpServletResponse response) {
    String header = response.getHeader(RateLimitFilter.HEADER_REMAINING);
    if (header == null) {
      return Integer.MAX_VALUE;
    }
    try {
      return Integer.parseInt(header);
    } catch (NumberFormatException ex) {
      return Integer.MAX_VALUE;
    }
  }

  @PostMapping("/refresh")
  @SecurityRequirement(name = OpenApiConfig.REFRESH_COOKIE_SCHEME)
  @Operation(
      operationId = "refreshAuthToken",
      summary = "Rotate refresh token and issue a new access token",
      description =
          "Rotates a valid refresh token presented in the __Secure-casino_rt cookie and returns a"
              + " new short-lived access token in the JSON body. Requires exact allowed Origin and"
              + " X-Casino-Client: web headers. Duplicate cookies return 401 without Set-Cookie or"
              + " rotation.",
      parameters = {
        @Parameter(
            name = CookieAuthCsrfFilter.CLIENT_HEADER_NAME,
            in = ParameterIn.HEADER,
            required = true,
            example = CookieAuthCsrfFilter.EXPECTED_CLIENT_VALUE)
      })
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "New access token issued and refresh cookie rotated"),
    @ApiResponse(
        responseCode = "401",
        description = "Duplicate, missing, invalid, expired, or reused refresh cookie"),
    @ApiResponse(
        responseCode = "403",
        description = "Rejected Origin/X-Casino-Client or self-excluded player"),
    @ApiResponse(responseCode = "429", description = "Rate limit exceeded")
  })
  public ResponseEntity<AuthTokenResponse> refresh(HttpServletRequest request) {
    String rawRefreshToken =
        switch (refreshCookieSupport.extractRefreshToken(request)) {
          case RefreshCookieSupport.CookieExtraction.Duplicate ignored ->
              throw duplicateRefreshCookie();
          case RefreshCookieSupport.CookieExtraction.Missing ignored ->
              throw new CasinoException(
                  HttpStatus.UNAUTHORIZED,
                  "INVALID_REFRESH_TOKEN",
                  "Invalid Refresh Token",
                  "The provided refresh token is invalid, expired, or revoked.",
                  null,
                  true);
          case RefreshCookieSupport.CookieExtraction.Present present -> present.value();
        };
    AuthService.AuthSessionResult session = authService.refresh(rawRefreshToken);
    return ResponseEntity.ok()
        .header(
            HttpHeaders.SET_COOKIE,
            refreshCookieSupport.createRefreshCookie(session.refreshToken()).toString())
        .body(session.tokenResponse());
  }

  @PostMapping("/logout")
  @SecurityRequirement(name = OpenApiConfig.REFRESH_COOKIE_SCHEME)
  @Operation(
      operationId = "logoutPlayer",
      summary = "Revoke refresh token and end session",
      description =
          "Revokes the refresh token presented in the __Secure-casino_rt cookie (if valid and"
              + " active) and clears the cookie. Requires exact allowed Origin and"
              + " X-Casino-Client: web headers; Authorization: Bearer is not required. Idempotent"
              + " if cookie is missing or already revoked; duplicate cookies return 401 without"
              + " Set-Cookie or revocation.",
      parameters = {
        @Parameter(
            name = CookieAuthCsrfFilter.CLIENT_HEADER_NAME,
            in = ParameterIn.HEADER,
            required = true,
            example = CookieAuthCsrfFilter.EXPECTED_CLIENT_VALUE)
      })
  @ApiResponses({
    @ApiResponse(responseCode = "204", description = "Session revoked and cookie cleared"),
    @ApiResponse(responseCode = "401", description = "Duplicate refresh token cookies presented"),
    @ApiResponse(responseCode = "403", description = "Rejected Origin or X-Casino-Client header"),
    @ApiResponse(responseCode = "429", description = "Rate limit exceeded")
  })
  public ResponseEntity<Void> logout(HttpServletRequest request) {
    String rawRefreshToken =
        switch (refreshCookieSupport.extractRefreshToken(request)) {
          case RefreshCookieSupport.CookieExtraction.Duplicate ignored ->
              throw duplicateRefreshCookie();
          case RefreshCookieSupport.CookieExtraction.Missing ignored -> null;
          case RefreshCookieSupport.CookieExtraction.Present present -> present.value();
        };
    authService.logout(rawRefreshToken);
    return ResponseEntity.noContent()
        .header(HttpHeaders.SET_COOKIE, refreshCookieSupport.clearRefreshCookie().toString())
        .build();
  }

  private static CasinoException duplicateRefreshCookie() {
    return new CasinoException(
        HttpStatus.UNAUTHORIZED,
        "INVALID_REFRESH_TOKEN",
        "Invalid Refresh Token",
        "Duplicate refresh token cookies are not permitted.");
  }
}
