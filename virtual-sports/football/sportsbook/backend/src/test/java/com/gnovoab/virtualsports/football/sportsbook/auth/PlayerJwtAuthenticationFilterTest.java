package com.gnovoab.virtualsports.football.sportsbook.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

@SuppressWarnings("NullAway")
class PlayerJwtAuthenticationFilterTest {

  private final PlayerJwtVerifier verifier = mock(PlayerJwtVerifier.class);
  private final JsonMapper jsonMapper = JsonMapper.builder().build();
  private final PlayerJwtAuthenticationFilter filter =
      new PlayerJwtAuthenticationFilter(verifier, jsonMapper, "https://example/errors");

  @AfterEach
  void clear() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void skipsNonV1Routes() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/health");
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter.doFilter(request, response, chain);
    assertThat(chain.getRequest()).isSameAs(request);
  }

  @Test
  void passesThroughWithoutBearerHeader() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/matches");
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter.doFilter(request, response, chain);
    assertThat(chain.getRequest()).isSameAs(request);
    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
  }

  @Test
  void authenticatesValidTokenAsPlayerRole() throws Exception {
    UUID playerId = UUID.randomUUID();
    when(verifier.verify("good")).thenReturn(new PlayerJwtClaims(playerId, "jti"));
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/matches");
    request.addHeader("Authorization", "Bearer good");
    MockFilterChain chain = new MockFilterChain();
    filter.doFilter(request, new MockHttpServletResponse(), chain);
    Authentication auth =
        java.util.Objects.requireNonNull(SecurityContextHolder.getContext().getAuthentication());
    assertThat(auth.getAuthorities()).extracting("authority").containsExactly("ROLE_PLAYER");
    assertThat(auth.getPrincipal()).isEqualTo(new AuthenticatedPlayer(playerId));
    assertThat(chain.getRequest()).isSameAs(request);
  }

  @Test
  void rejectsInvalidTokenWith401Problem() throws Exception {
    when(verifier.verify("bad")).thenThrow(new InvalidPlayerTokenException("x"));
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/matches");
    request.addHeader("Authorization", "Bearer bad");
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter.doFilter(request, response, chain);
    assertThat(response.getStatus()).isEqualTo(401);
    assertThat(response.getContentType()).startsWith("application/problem+json");
    assertThat(response.getContentAsString())
        .contains("\"errorCode\":\"UNAUTHORIZED\"")
        .contains("https://example/errors/unauthorized");
    assertThat(chain.getRequest()).isNull();
    assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
  }

  @Test
  void failsClosedWith503WhenJwksUnavailable() throws Exception {
    when(verifier.verify("bad")).thenThrow(new JwksUnavailableException("down"));
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/matches");
    request.addHeader("Authorization", "Bearer bad");
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter.doFilter(request, response, chain);
    assertThat(response.getStatus()).isEqualTo(503);
    assertThat(response.getContentAsString()).contains("SERVICE_UNAVAILABLE");
    assertThat(chain.getRequest()).isNull();
  }

  @Test
  void containsUnexpectedFilterExceptionsAs503() throws Exception {
    when(verifier.verify("boom")).thenThrow(new IllegalStateException("boom"));
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/matches");
    request.addHeader("Authorization", "Bearer boom");
    MockHttpServletResponse response = new MockHttpServletResponse();
    MockFilterChain chain = new MockFilterChain();
    filter.doFilter(request, response, chain);
    assertThat(response.getStatus()).isEqualTo(503);
    assertThat(chain.getRequest()).isNull();
  }

  @Test
  void bearerHelperExtractsToken() {
    MockHttpServletRequest request = new MockHttpServletRequest();
    assertThat(PlayerJwtAuthenticationFilter.bearerToken(request)).isNull();
    request.addHeader("Authorization", "Basic abc");
    assertThat(PlayerJwtAuthenticationFilter.bearerToken(request)).isNull();
    request = new MockHttpServletRequest();
    request.addHeader("Authorization", "Bearer xyz");
    assertThat(PlayerJwtAuthenticationFilter.bearerToken(request)).isEqualTo("xyz");
  }

  @Test
  void unauthorizedErrorCodeDetailMatchesContract() {
    assertThat(SportsbookErrorCode.UNAUTHORIZED.detail())
        .isEqualTo("Missing, invalid, or expired authentication credentials.");
    assertThat(SportsbookErrorCode.ODDS_MISMATCH.slug()).isEqualTo("odds-mismatch");
  }
}
