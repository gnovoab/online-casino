package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import jakarta.servlet.FilterChain;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

@DisplayName("InternalRouteAuthorizationFilter Tests (board #451)")
class InternalRouteAuthorizationFilterTest {

  private final InternalRouteAuthorizationFilter filter = new InternalRouteAuthorizationFilter();
  private final String playerId = UUID.randomUUID().toString();

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Legacy null allowedOperations passes every internal route including unknown paths")
  void legacyNullAllowedOperationsPassesThrough() throws Exception {
    setPrincipal(null);
    for (String path :
        List.of(
            "/v1/internal/wallets/" + playerId + "/wagers",
            "/v1/internal/wallets/" + playerId + "/payouts",
            "/v1/internal/wallets/" + playerId + "/refunds",
            "/v1/internal/wallets/" + playerId + "/ledger-entries",
            "/v1/internal/wallets/" + playerId + "/unknown")) {
      MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
      MockHttpServletResponse response = new MockHttpServletResponse();
      FilterChain chain = mock(FilterChain.class);
      filter.doFilter(request, response, chain);
      verify(chain).doFilter(request, response);
    }
  }

  @Test
  @DisplayName("Explicit allow-list admits only allowed operations and methods")
  void explicitAllowListEnforced() throws Exception {
    setPrincipal(Set.of("wagers", "payouts", "ledger-entries"));
    assertPasses("POST", "/v1/internal/wallets/" + playerId + "/wagers");
    assertPasses("POST", "/v1/internal/wallets/" + playerId + "/payouts");
    assertPasses("GET", "/v1/internal/wallets/" + playerId + "/ledger-entries");
    assertForbidden("POST", "/v1/internal/wallets/" + playerId + "/refunds");
    assertForbidden("GET", "/v1/internal/wallets/" + playerId + "/wagers");
    assertForbidden("POST", "/v1/internal/wallets/" + playerId + "/unknown");
    assertForbidden("POST", "/v1/internal/other");
  }

  @Test
  @DisplayName("Football allow-list admits all four operations and denies unknown paths")
  void footballAllowList() throws Exception {
    setPrincipal(Set.of("wagers", "payouts", "refunds", "ledger-entries"));
    assertPasses("POST", "/v1/internal/wallets/" + playerId + "/wagers");
    assertPasses("POST", "/v1/internal/wallets/" + playerId + "/payouts");
    assertPasses("POST", "/v1/internal/wallets/" + playerId + "/refunds");
    assertPasses("GET", "/v1/internal/wallets/" + playerId + "/ledger-entries");
    assertForbidden("POST", "/v1/internal/wallets/" + playerId + "/unknown");
    assertForbidden("GET", "/v1/internal/wallets/" + playerId + "/refunds");
  }

  @Test
  @DisplayName("Unauthenticated or non-service principals pass through to the security chain")
  void nonServicePrincipalPassesThrough() throws Exception {
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/v1/internal/wallets/" + playerId + "/refunds");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    filter.doFilter(request, response, chain);
    verify(chain).doFilter(request, response);

    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "player", null, List.of(new SimpleGrantedAuthority("ROLE_PLAYER"))));
    FilterChain playerChain = mock(FilterChain.class);
    filter.doFilter(request, response, playerChain);
    verify(playerChain).doFilter(request, response);
  }

  @Test
  @DisplayName("403 ProblemDetail has no-store, no CORS headers and never invokes the chain")
  void forbiddenResponseIsLeakFreeNoStoreNoCors() throws Exception {
    setPrincipal(Set.of("wagers", "payouts", "ledger-entries"));
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/v1/internal/wallets/" + playerId + "/refunds");
    request.addHeader(HttpHeaders.ORIGIN, "https://uat.example.test");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
    assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isNull();
    assertThat(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS)).isNull();
    assertThat(response.getContentAsString())
        .contains("\"status\":403")
        .contains("\"errorCode\":\"FORBIDDEN\"")
        .doesNotContain(playerId);
    verify(chain, never()).doFilter(any(), any());
  }

  private void assertPasses(String method, String path) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    filter.doFilter(request, response, chain);
    verify(chain).doFilter(request, response);
  }

  private void assertForbidden(String method, String path) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    filter.doFilter(request, response, chain);
    assertThat(response.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
    assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(response.getContentAsString()).contains("\"errorCode\":\"FORBIDDEN\"");
    verify(chain, never()).doFilter(any(), any());
  }

  private static void setPrincipal(@Nullable Set<String> ops) {
    AuthenticatedService principal =
        new AuthenticatedService(
            "slot-engine",
            UUID.randomUUID().toString(),
            Set.of("classic-3reel"),
            new BigDecimal("1000.00"),
            new BigDecimal("250000.00"),
            ops);
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_GAME_SERVICE"))));
  }
}
