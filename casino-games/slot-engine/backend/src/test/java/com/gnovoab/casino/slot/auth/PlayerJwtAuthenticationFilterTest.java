package com.gnovoab.casino.slot.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

@DisplayName("PlayerJwtAuthenticationFilter — 401/503 fail-closed & ROLE_PLAYER wiring")
class PlayerJwtAuthenticationFilterTest {

  private final PlayerJwtVerifier verifier = mock(PlayerJwtVerifier.class);
  private final PlayerJwtAuthenticationFilter filter = new PlayerJwtAuthenticationFilter(verifier);

  @AfterEach
  void clearContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Missing Authorization continues unauthenticated without error")
  void missingAuthorizationContinues() throws Exception {
    MockHttpServletRequest request =
        new MockHttpServletRequest("GET", "/v1/slots/classic-3reel/config");
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicReference<Authentication> seen = new AtomicReference<>();
    FilterChain chain =
        (req, res) -> seen.set(SecurityContextHolder.getContext().getAuthentication());

    filter.doFilter(request, response, chain);

    assertThat(seen.get()).isNull();
    assertThat(response.getStatus()).isEqualTo(200);
  }

  @Test
  @DisplayName("Non-Bearer Authorization returns 401 ProblemDetail and skips chain")
  void nonBearerRejected() throws Exception {
    MockHttpServletRequest request =
        new MockHttpServletRequest("GET", "/v1/slots/classic-3reel/config");
    request.addHeader(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(401);
    assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(response.getContentAsString())
        .contains("\"errorCode\":\"UNAUTHORIZED\"")
        .contains("\"type\":\"https://casino.gnovoab.com/errors/unauthorized\"")
        .doesNotContain("dXNlcjpwYXNz");
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName(
      "Verified token sets PlayerPrincipal with ROLE_PLAYER and clears context after chain")
  void verifiedTokenAuthenticates() throws Exception {
    UUID playerId = UUID.randomUUID();
    when(verifier.verify("good-token"))
        .thenReturn(new PlayerVerificationResult.Verified(new PlayerPrincipal(playerId)));
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/v1/slots/classic-3reel/rounds");
    request.addHeader(HttpHeaders.AUTHORIZATION, "bEaReR good-token");
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicReference<Authentication> seen = new AtomicReference<>();
    FilterChain chain =
        (req, res) -> seen.set(SecurityContextHolder.getContext().getAuthentication());

    filter.doFilter(request, response, chain);

    Authentication authentication = java.util.Objects.requireNonNull(seen.get());
    assertThat(authentication.getPrincipal()).isEqualTo(new PlayerPrincipal(playerId));
    assertThat(authentication.getAuthorities())
        .extracting("authority")
        .containsExactly("ROLE_PLAYER");
    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
  }

  @Test
  @DisplayName("Rejected token returns 401 UNAUTHORIZED and never calls the chain")
  void rejectedTokenReturns401() throws Exception {
    when(verifier.verify("bad")).thenReturn(PlayerVerificationResult.Rejected.INSTANCE);
    MockHttpServletRequest request =
        new MockHttpServletRequest("GET", "/v1/slots/classic-3reel/config");
    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer bad");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(401);
    assertThat(response.getContentAsString()).contains("\"errorCode\":\"UNAUTHORIZED\"");
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName("Unavailable JWKS returns fail-closed 503 SERVICE_UNAVAILABLE with Retry-After")
  void unavailableReturns503() throws Exception {
    when(verifier.verify("token")).thenReturn(PlayerVerificationResult.Unavailable.INSTANCE);
    MockHttpServletRequest request =
        new MockHttpServletRequest("GET", "/v1/slots/classic-3reel/config");
    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer token");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(503);
    assertThat(response.getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("2");
    assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(response.getContentAsString())
        .contains("\"errorCode\":\"SERVICE_UNAVAILABLE\"")
        .contains("\"type\":\"https://casino.gnovoab.com/errors/service-unavailable\"")
        .doesNotContain("token");
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName("Propagates downstream exceptions and still clears SecurityContext")
  void clearsContextOnChainException() {
    UUID playerId = UUID.randomUUID();
    when(verifier.verify("good-token"))
        .thenReturn(new PlayerVerificationResult.Verified(new PlayerPrincipal(playerId)));
    MockHttpServletRequest request =
        new MockHttpServletRequest("GET", "/v1/slots/classic-3reel/config");
    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer good-token");
    MockHttpServletResponse response = new MockHttpServletResponse();
    Throwable thrown =
        catchThrowable(() ->
            filter.doFilter(
                request,
                response,
                (req, res) -> {
                  throw new ServletException("boom");
                }));
    assertThat(thrown).isInstanceOf(ServletException.class);
    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
  }

  @Test
  @DisplayName("Skips auth parsing on permitted non-API paths such as actuator health")
  void skipsAuthParsingOnNonApiPaths() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/health");
    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer bad-token");
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicBoolean chainCalled = new AtomicBoolean();
    FilterChain chain = (req, res) -> chainCalled.set(true);

    filter.doFilter(request, response, chain);

    assertThat(chainCalled).isTrue();
    verify(verifier, never()).verify(any());
    assertThat(response.getStatus()).isEqualTo(200);
  }

  @Test
  @DisplayName("Skips auth parsing on servlet ERROR dispatch so errors are not masked as 401")
  void skipsAuthParsingOnErrorDispatch() throws Exception {
    MockHttpServletRequest request =
        new MockHttpServletRequest("GET", "/v1/slots/classic-3reel/config");
    request.setDispatcherType(DispatcherType.ERROR);
    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer bad-token");
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicBoolean chainCalled = new AtomicBoolean();
    FilterChain chain = (req, res) -> chainCalled.set(true);

    filter.doFilter(request, response, chain);

    assertThat(chainCalled).isTrue();
    verify(verifier, never()).verify(any());
  }

  @Test
  @DisplayName("Unexpected verifier exception fails closed with 503 and never leaks the token")
  void verifierExceptionFailsClosed503() throws Exception {
    when(verifier.verify("token")).thenThrow(new IllegalStateException("unexpected"));
    MockHttpServletRequest request =
        new MockHttpServletRequest("GET", "/v1/slots/classic-3reel/config");
    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer token");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(503);
    assertThat(response.getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("2");
    assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(response.getContentAsString())
        .contains("\"errorCode\":\"SERVICE_UNAVAILABLE\"")
        .contains("\"type\":\"https://casino.gnovoab.com/errors/service-unavailable\"")
        .doesNotContain("token");
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName("Default branch of ProblemDetail writer is exercised indirectly via rejection")
  void otherAuthErrorCodesShareProblemWriter() throws Exception {
    // Guard against accidental response body content changes on IOException paths is covered by
    // other tests; here verify a null token body substring never contains Authorization header.
    when(verifier.verify("")).thenReturn(PlayerVerificationResult.Rejected.INSTANCE);
    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getHeader(HttpHeaders.AUTHORIZATION)).thenReturn("Bearer ");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    filter.doFilter(request, response, chain);
    assertThat(response.getStatus()).isEqualTo(401);
    assertThat(response.getContentAsString()).doesNotContain("Bearer");
    verify(chain, never()).doFilter(any(), any());
  }
}
