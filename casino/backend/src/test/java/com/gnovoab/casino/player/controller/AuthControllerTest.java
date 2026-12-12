package com.gnovoab.casino.player.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.player.domain.AuthTokenResponse;
import com.gnovoab.casino.player.domain.LoginRequest;
import com.gnovoab.casino.player.domain.PlayerProfileResponse;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.RefreshTokenRequest;
import com.gnovoab.casino.player.domain.RegisterPlayerRequest;
import com.gnovoab.casino.player.service.AuthService;
import com.gnovoab.casino.player.service.RegistrationService;
import com.gnovoab.casino.shared.security.AuthenticatedPlayer;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@DisplayName("AuthController Unit Tests")
class AuthControllerTest {

  private AuthService authService;
  private RegistrationService registrationService;
  private AuthController controller;

  @BeforeEach
  void setUp() {
    authService = mock(AuthService.class);
    registrationService = mock(RegistrationService.class);
    controller = new AuthController(authService, registrationService);
  }

  @Test
  @DisplayName("register delegates to RegistrationService and returns 201 Created with profile")
  void registerReturns201AndDelegates() {
    RegisterPlayerRequest request =
        new RegisterPlayerRequest(
            "Jane",
            "Doe",
            LocalDate.of(1992, 5, 14),
            "10 Downing Street",
            "London",
            "SW1A 2AA",
            "GB",
            "jane@example.com",
            "jane_doe",
            "StrongPass123!");
    PlayerProfileResponse expected =
        new PlayerProfileResponse(
            UUID.randomUUID(),
            "jane@example.com",
            "jane_doe",
            "Jane",
            "Doe",
            PlayerStatus.ACTIVE,
            Instant.parse("2026-12-11T12:00:00Z"));
    when(registrationService.register(request)).thenReturn(expected);

    ResponseEntity<PlayerProfileResponse> response = controller.register(request);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(response.getBody()).isEqualTo(expected);
    verify(registrationService).register(request);
  }

  @Test
  @DisplayName("login delegates to AuthService and returns 200 OK with auth tokens")
  void loginReturns200AndDelegates() {
    LoginRequest request = new LoginRequest("jane_doe", "StrongPass123!");
    AuthTokenResponse expected =
        new AuthTokenResponse("jwt-access", "Bearer", 900L, "rt_token", null);
    when(authService.login(request)).thenReturn(expected);

    ResponseEntity<AuthTokenResponse> response = controller.login(request);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isEqualTo(expected);
    verify(authService).login(request);
  }

  @Test
  @DisplayName("refresh delegates to AuthService and returns 200 OK with rotated tokens")
  void refreshReturns200AndDelegates() {
    RefreshTokenRequest request = new RefreshTokenRequest("rt_01234567890123456789012345678901");
    AuthTokenResponse expected =
        new AuthTokenResponse(
            "jwt-new", "Bearer", 900L, "rt_new", Instant.parse("2026-12-11T12:00:00Z"));
    when(authService.refresh(request)).thenReturn(expected);

    ResponseEntity<AuthTokenResponse> response = controller.refresh(request);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isEqualTo(expected);
    verify(authService).refresh(request);
  }

  @Test
  @DisplayName("logout delegates to AuthService and returns 204 No Content")
  void logoutReturns204AndDelegates() {
    UUID playerId = UUID.randomUUID();
    AuthenticatedPlayer principal = new AuthenticatedPlayer(playerId, "jane_doe");
    RefreshTokenRequest request = new RefreshTokenRequest("rt_01234567890123456789012345678901");

    ResponseEntity<Void> response = controller.logout(principal, request);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(response.getBody()).isNull();
    verify(authService).logout(playerId, request);
  }
}
