package com.gnovoab.casino.player.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.player.domain.AuthTokenResponse;
import com.gnovoab.casino.player.domain.LoginRequest;
import com.gnovoab.casino.player.domain.PlayerProfileResponse;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.RegisterPlayerRequest;
import com.gnovoab.casino.player.service.AuthService;
import com.gnovoab.casino.player.service.RegistrationService;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.JwtProperties;
import com.gnovoab.casino.shared.security.RefreshCookieSupport;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

@DisplayName("AuthController Unit Tests (ADR-005)")
class AuthControllerTest {

  private AuthService authService;
  private RegistrationService registrationService;
  private RefreshCookieSupport refreshCookieSupport;
  private AuthController controller;

  @BeforeEach
  void setUp() {
    authService = mock(AuthService.class);
    registrationService = mock(RegistrationService.class);
    refreshCookieSupport =
        new RefreshCookieSupport(new JwtProperties(null, null, 900L, 7L, null, null, true));
    controller = new AuthController(authService, registrationService, refreshCookieSupport);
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
  @DisplayName(
      "AC-LOG-1 & ADR-005: login returns 200 OK with access token body and __Secure-casino_rt"
          + " Set-Cookie")
  void loginReturns200WithCookieAndNoRefreshTokenInBody() {
    LoginRequest request = new LoginRequest("jane_doe", "StrongPass123!");
    AuthTokenResponse body = new AuthTokenResponse("jwt-access", "Bearer", 900L, null);
    when(authService.login(request))
        .thenReturn(new AuthService.AuthSessionResult(body, "rt_token"));

    ResponseEntity<AuthTokenResponse> response = controller.login(request);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isEqualTo(body);
    assertThat(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE))
        .contains("__Secure-casino_rt=rt_token")
        .contains("Path=/v1/auth")
        .contains("Max-Age=604800")
        .contains("HttpOnly")
        .contains("Secure")
        .contains("SameSite=Strict")
        .doesNotContain("Domain=");
    verify(authService).login(request);
  }

  @Test
  @DisplayName(
      "AC-LOG-7 & ADR-005: refresh reads __Secure-casino_rt cookie and sets rotated Set-Cookie")
  void refreshReturns200WithRotatedCookie() {
    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/refresh");
    req.setCookies(new Cookie(RefreshCookieSupport.COOKIE_NAME, "rt_old"));
    AuthTokenResponse body =
        new AuthTokenResponse("jwt-new", "Bearer", 900L, Instant.parse("2026-12-11T12:00:00Z"));
    when(authService.refresh("rt_old"))
        .thenReturn(new AuthService.AuthSessionResult(body, "rt_new"));

    ResponseEntity<AuthTokenResponse> response = controller.refresh(req);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isEqualTo(body);
    assertThat(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE))
        .contains("__Secure-casino_rt=rt_new")
        .contains("Max-Age=604800");
    verify(authService).refresh("rt_old");
  }

  @Test
  @DisplayName(
      "AC-LOG-7 & ADR-005: refresh rejects missing cookie with 401 and clearRefreshCookie=true")
  void refreshMissingCookieThrows401WithClearCookie() {
    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/refresh");

    assertThatThrownBy(() -> controller.refresh(req))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("INVALID_REFRESH_TOKEN");
          assertThat(ce.isClearRefreshCookie()).isTrue();
        });
    verify(authService, never()).refresh(org.mockito.ArgumentMatchers.any());
  }

  @Test
  @DisplayName(
      "AC-LOG-7 & ADR-005: refresh rejects duplicate cookies with 401, no ClearCookie, and no"
          + " rotation")
  void refreshDuplicateCookiesThrows401WithoutClearCookie() {
    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/refresh");
    req.setCookies(
        new Cookie(RefreshCookieSupport.COOKIE_NAME, "rt_1"),
        new Cookie(RefreshCookieSupport.COOKIE_NAME, "rt_2"));

    assertThatThrownBy(() -> controller.refresh(req))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("INVALID_REFRESH_TOKEN");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });
    verify(authService, never()).refresh(org.mockito.ArgumentMatchers.any());
  }

  @Test
  @DisplayName(
      "AC-LOG-8 & ADR-005: logout revokes cookie token and returns 204 No Content with ClearCookie")
  void logoutReturns204WithClearCookie() {
    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/logout");
    req.setCookies(new Cookie(RefreshCookieSupport.COOKIE_NAME, "rt_active"));

    ResponseEntity<Void> response = controller.logout(req);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(response.getBody()).isNull();
    assertThat(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE))
        .contains("__Secure-casino_rt=")
        .contains("Max-Age=0")
        .contains("Path=/v1/auth")
        .contains("HttpOnly")
        .contains("Secure")
        .contains("SameSite=Strict")
        .doesNotContain("Domain=");
    verify(authService).logout("rt_active");
  }

  @Test
  @DisplayName("AC-LOG-8 & ADR-005: logout with missing cookie is idempotent (204 + ClearCookie)")
  void logoutMissingCookieReturns204WithClearCookie() {
    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/logout");

    ResponseEntity<Void> response = controller.logout(req);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");
    verify(authService).logout(null);
  }

  @Test
  @DisplayName(
      "AC-LOG-8 & ADR-005: logout rejects duplicate cookies with 401, no ClearCookie, and no"
          + " revocation")
  void logoutDuplicateCookiesThrows401WithoutClearCookie() {
    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/logout");
    req.setCookies(
        new Cookie(RefreshCookieSupport.COOKIE_NAME, "rt_1"),
        new Cookie(RefreshCookieSupport.COOKIE_NAME, "rt_2"));

    assertThatThrownBy(() -> controller.logout(req))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("INVALID_REFRESH_TOKEN");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });
    verify(authService, never()).logout(org.mockito.ArgumentMatchers.any());
  }
}
