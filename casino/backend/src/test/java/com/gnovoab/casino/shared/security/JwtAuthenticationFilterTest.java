package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import java.util.List;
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
        new RefreshCookieSupport(new JwtProperties(null, null, 900L, 7L, null, null, true));
    CorsProperties corsProperties = new CorsProperties(List.of("http://localhost:5173"), true);
    filter = new JwtAuthenticationFilter(jwtService, statusPort, cookieSupport, corsProperties);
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
    assertThat(java.util.Objects.requireNonNull(auth).getPrincipal()).isEqualTo(player);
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
    assertThat(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .isEqualTo("http://localhost:5173");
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
}
