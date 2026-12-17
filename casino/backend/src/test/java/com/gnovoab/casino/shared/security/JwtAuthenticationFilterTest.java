package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

@DisplayName("JwtAuthenticationFilter Unit Tests")
class JwtAuthenticationFilterTest {

  private JwtService jwtService;
  private PlayerAccessStatusPort statusPort;
  private JwtAuthenticationFilter filter;

  @BeforeEach
  void setUp() {
    jwtService = mock(JwtService.class);
    statusPort = mock(PlayerAccessStatusPort.class);
    RefreshCookieSupport cookieSupport =
        new RefreshCookieSupport(new JwtProperties(null, null, 900L, 7L, null, null, true, null));
    filter = new JwtAuthenticationFilter(jwtService, statusPort, cookieSupport);
    SecurityContextHolder.clearContext();
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Valid JWT for ACTIVE player sets authentication and continues filter chain")
  void activePlayerAuthenticates() throws Exception {
    UUID playerId = UUID.randomUUID();
    AuthenticatedPlayer player = new AuthenticatedPlayer(playerId, "jane_doe");
    when(jwtService.verifyAccessToken("valid-token")).thenReturn(Optional.of(player));
    when(statusPort.lookupStatus(playerId)).thenReturn(PlayerAccessStatusPort.AccessStatus.ACTIVE);

    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/wallets/me");
    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer valid-token");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    var auth = SecurityContextHolder.getContext().getAuthentication();
    assertThat(auth).isNotNull();
    assertThat(Objects.requireNonNull(auth).getPrincipal()).isEqualTo(player);
    verify(chain).doFilter(request, response);
  }

  @Test
  @DisplayName(
      "AC-SE-1: Valid JWT for SELF_EXCLUDED player short-circuits with 403 SELF_EXCLUDED and"
          + " ClearCookie")
  void selfExcludedPlayerReturns403Immediately() throws Exception {
    UUID playerId = UUID.randomUUID();
    AuthenticatedPlayer player = new AuthenticatedPlayer(playerId, "jane_doe");
    when(jwtService.verifyAccessToken("valid-token")).thenReturn(Optional.of(player));
    when(statusPort.lookupStatus(playerId))
        .thenReturn(PlayerAccessStatusPort.AccessStatus.SELF_EXCLUDED);

    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/wallets/me");
    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer valid-token");
    request.addHeader(HttpHeaders.ORIGIN, "http://localhost:5173");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
    assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(response.getContentAsString()).contains("\"errorCode\":\"SELF_EXCLUDED\"");
    assertThat(response.getHeader(HttpHeaders.SET_COOKIE))
        .contains("__Secure-casino_rt=")
        .contains("Max-Age=0");
    assertThat(response.getHeaders(HttpHeaders.VARY)).isEmpty();
    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    verify(chain, never()).doFilter(request, response);
  }

  @Test
  @DisplayName("Valid JWT for missing player leaves SecurityContext unauthenticated")
  void missingPlayerRemainsUnauthenticated() throws Exception {
    UUID playerId = UUID.randomUUID();
    AuthenticatedPlayer player = new AuthenticatedPlayer(playerId, "ghost");
    when(jwtService.verifyAccessToken("valid-token")).thenReturn(Optional.of(player));
    when(statusPort.lookupStatus(playerId))
        .thenReturn(PlayerAccessStatusPort.AccessStatus.NOT_FOUND);

    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/wallets/me");
    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer valid-token");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    verify(chain).doFilter(request, response);
  }

  @Test
  @DisplayName("Request without Authorization Bearer header passes through unauthenticated")
  void missingBearerHeaderPassesThrough() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/lobby/games");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    verify(chain).doFilter(request, response);
  }

  @Test
  @DisplayName("Status lookup failure returns 503 problem+json without ClearCookie or chain call")
  void statusLookupFailureReturns503() throws Exception {
    UUID playerId = UUID.randomUUID();
    when(jwtService.verifyAccessToken("valid-token"))
        .thenReturn(Optional.of(new AuthenticatedPlayer(playerId, "jane_doe")));
    when(statusPort.lookupStatus(playerId))
        .thenThrow(new IllegalStateException("jdbc:postgresql://secret-host timeout"));

    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/wallets/me");
    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer valid-token");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
    assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(response.getContentAsString())
        .contains("\"status\":503")
        .contains("\"detail\":\"Account status could not be verified. Please retry shortly.\"")
        .contains("\"errorCode\":\"SERVICE_UNAVAILABLE\"")
        .doesNotContain("secret-host");
    assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName("Invalid Bearer token never consults the status port")
  void invalidBearerDoesNotCallStatusPort() throws Exception {
    when(jwtService.verifyAccessToken("bad-token")).thenReturn(Optional.empty());

    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/wallets/me");
    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer bad-token");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    verifyNoInteractions(statusPort);
    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    verify(chain).doFilter(request, response);
  }

  @Test
  @DisplayName("permitAll and cookie-auth routes are never guarded, even with a Bearer token")
  void publicRoutesAreNotFiltered() throws Exception {
    String[][] routes = {
      {"POST", "/v1/auth/refresh"},
      {"POST", "/v1/auth/logout"},
      {"POST", "/v1/auth/login"},
      {"POST", "/v1/auth/register"},
      {"GET", "/v1/lobby/games"},
      {"GET", "/actuator/health"},
      {"GET", "/actuator/health/liveness"}
    };
    for (String[] route : routes) {
      MockHttpServletRequest request = new MockHttpServletRequest(route[0], route[1]);
      request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer stale-token");
      FilterChain chain = mock(FilterChain.class);
      MockHttpServletResponse response = new MockHttpServletResponse();

      filter.doFilter(request, response, chain);

      verify(chain).doFilter(request, response);
    }
    verifyNoInteractions(jwtService, statusPort);
  }

  @Test
  @DisplayName(
      "WI-OC-04: JwtService verification failure is contained as RFC 7807 503 without invoking"
          + " the filter chain")
  void tokenVerificationFailureReturns503WithoutChain() throws Exception {
    when(jwtService.verifyAccessToken("valid-token"))
        .thenThrow(new IllegalStateException("keystore exploded secret-detail"));

    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/wallets/me");
    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer valid-token");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
    assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(response.getContentAsString())
        .contains("\"status\":503")
        .contains("\"detail\":\"Service temporarily unavailable. Please retry shortly.\"")
        .doesNotContain("Account status could not be verified")
        .contains("\"errorCode\":\"SERVICE_UNAVAILABLE\"")
        .doesNotContain("secret-detail")
        .doesNotContain("IllegalStateException");
    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName(
      "WI-OC-04: RefreshCookieSupport failure on the SELF_EXCLUDED path is contained as RFC 7807"
          + " 503 without invoking the filter chain")
  void clearCookieFailureReturns503WithoutChain() throws Exception {
    RefreshCookieSupport throwingSupport = mock(RefreshCookieSupport.class);
    when(throwingSupport.clearRefreshCookie())
        .thenThrow(new IllegalStateException("cookie-builder secret-detail"));
    JwtAuthenticationFilter throwingFilter =
        new JwtAuthenticationFilter(jwtService, statusPort, throwingSupport);
    UUID playerId = UUID.randomUUID();
    when(jwtService.verifyAccessToken("valid-token"))
        .thenReturn(Optional.of(new AuthenticatedPlayer(playerId, "jane_doe")));
    when(statusPort.lookupStatus(playerId))
        .thenReturn(PlayerAccessStatusPort.AccessStatus.SELF_EXCLUDED);

    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/wallets/me");
    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer valid-token");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    throwingFilter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
    assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(response.getContentAsString())
        .contains("\"detail\":\"Service temporarily unavailable. Please retry shortly.\"")
        .doesNotContain("Account status could not be verified")
        .contains("\"errorCode\":\"SERVICE_UNAVAILABLE\"")
        .doesNotContain("secret-detail");
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName("Method mismatch on a public path is still guarded")
  void wrongMethodOnPublicPathIsGuarded() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/auth/refresh");
    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer stale-token");
    when(jwtService.verifyAccessToken("stale-token")).thenReturn(Optional.empty());

    filter.doFilter(request, new MockHttpServletResponse(), mock(FilterChain.class));

    verify(jwtService).verifyAccessToken("stale-token");
  }
}
