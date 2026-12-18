package com.gnovoab.virtualsports.football.engine.snapshot.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.engine.config.ErrorProperties;
import com.gnovoab.virtualsports.football.engine.testsupport.JwtTestSupport;
import com.gnovoab.virtualsports.football.engine.testsupport.MutableClock;
import com.gnovoab.virtualsports.football.engine.testsupport.NullValues;
import jakarta.servlet.FilterChain;
import java.security.KeyPair;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("SnapshotReaderAuthFilter — snapshot auth, rate limit, and fail-closed responses")
class SnapshotReaderAuthFilterTest {

  private static final String NOW_STRING = "2026-12-17T12:00:00Z";
  private static final Instant NOW = Instant.parse(NOW_STRING);
  private static final String READER = "virtual-football-sportsbook";
  private static final String AUDIENCE = "virtual-football-engine-snapshot";
  private static final KeyPair KEYS = JwtTestSupport.rsaKeyPair();
  private static final String KID = "kid-1";
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private final MutableClock clock = new MutableClock(NOW);
  private final ErrorProperties errors = new ErrorProperties("https://engine.gnovoab.com/errors");

  @AfterEach
  void clearContext() {
    SecurityContextHolder.clearContext();
  }

  private SnapshotProperties properties(boolean enabled, int limit) {
    return new SnapshotProperties(
        enabled,
        AUDIENCE,
        60,
        limit,
        0,
        Map.of(
            READER,
            new SnapshotProperties.Reader(
                true, JwtTestSupport.publicKeysJson(KID, KEYS.getPublic()))));
  }

  private SnapshotReaderAuthFilter filter(boolean enabled, int limit) {
    SnapshotProperties props = properties(enabled, limit);
    return new SnapshotReaderAuthFilter(
        props,
        new SnapshotReaderVerifier(props, clock),
        new SnapshotRateLimiter(props, clock),
        errors,
        MAPPER);
  }

  private static Map<String, Object> claims() {
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", READER);
    claims.put("sub", READER);
    claims.put("aud", AUDIENCE);
    claims.put("iat", NOW.getEpochSecond());
    claims.put("exp", NOW.getEpochSecond() + 60);
    claims.put("jti", UUID.randomUUID().toString());
    claims.put("scope", "SNAPSHOT_READER");
    return claims;
  }

  private static String token(Map<String, Object> claims) {
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("alg", "RS256");
    header.put("typ", "JWT");
    header.put("kid", KID);
    return JwtTestSupport.token(KEYS.getPrivate(), header, claims);
  }

  private static MockHttpServletRequest request(
      String method, String path, @Nullable String authorization) {
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    request.setRequestURI(path);
    if (authorization != null) {
      request.addHeader("Authorization", authorization);
    }
    return request;
  }

  @Test
  @DisplayName(
      "authenticates a valid reader token, sets SecurityContext, and emits rate-limit headers")
  void authenticatesValidToken() throws Exception {
    SnapshotReaderAuthFilter filter = filter(true, 2);
    MockHttpServletRequest request =
        request("GET", "/v1/matches/active", "Bearer " + token(claims()));
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicBoolean chainCalled = new AtomicBoolean();
    AtomicReference<Authentication> authentication = new AtomicReference<>();
    FilterChain chain =
        (req, res) -> {
          chainCalled.set(true);
          authentication.set(SecurityContextHolder.getContext().getAuthentication());
        };

    filter.doFilter(request, response, chain);

    assertThat(chainCalled).isTrue();
    assertThat(authentication.get()).isNotNull();
    Authentication captured = Objects.requireNonNull(authentication.get());
    assertThat(captured.getName()).isEqualTo(READER);
    assertThat(captured.getAuthorities())
        .extracting(Object::toString)
        .containsExactly("ROLE_SNAPSHOT_READER");
    assertThat(response.getHeader("RateLimit-Limit")).isEqualTo("2");
    assertThat(response.getHeader("RateLimit-Remaining")).isEqualTo("1");
    assertThat(response.getHeader("RateLimit-Reset")).isEqualTo("60");
    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
  }

  @Test
  @DisplayName("rejects missing/invalid tokens with 401 RFC 7807 and does not continue the chain")
  void rejectsUnauthorized() throws Exception {
    SnapshotReaderAuthFilter filter = filter(true, 2);
    for (String authorization : new String[] {null, "Bearer not-a-jwt"}) {
      MockHttpServletRequest request = request("GET", "/v1/matches/active", authorization);
      MockHttpServletResponse response = new MockHttpServletResponse();
      AtomicBoolean chainCalled = new AtomicBoolean();
      FilterChain chain = (req, res) -> chainCalled.set(true);

      filter.doFilter(request, response, chain);

      assertThat(chainCalled).isFalse();
      assertThat(response.getStatus()).isEqualTo(401);
      assertThat(response.getContentType()).isEqualTo("application/problem+json");
      assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
      assertThat(response.getContentAsString())
          .contains("\"errorCode\":\"UNAUTHORIZED\"")
          .contains("https://engine.gnovoab.com/errors/unauthorized")
          .contains("Missing, invalid, or expired snapshot reader authentication credentials.");
    }
  }

  @Test
  @DisplayName("returns 403 FORBIDDEN for a valid token lacking SNAPSHOT_READER scope")
  void rejectsForbidden() throws Exception {
    SnapshotReaderAuthFilter filter = filter(true, 2);
    Map<String, Object> claims = claims();
    claims.remove("scope");
    MockHttpServletRequest request =
        request("GET", "/v1/matches/active", "Bearer " + token(claims));
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicBoolean chainCalled = new AtomicBoolean();

    filter.doFilter(request, response, (req, res) -> chainCalled.set(true));

    assertThat(chainCalled).isFalse();
    assertThat(response.getStatus()).isEqualTo(403);
    assertThat(response.getContentAsString())
        .contains("\"errorCode\":\"FORBIDDEN\"")
        .contains("https://engine.gnovoab.com/errors/forbidden");
  }

  @Test
  @DisplayName("returns 429 RATE_LIMIT_EXCEEDED with Retry-After and RateLimit-* headers")
  void enforcesRateLimit() throws Exception {
    SnapshotReaderAuthFilter filter = filter(true, 1);
    MockHttpServletResponse firstResponse = new MockHttpServletResponse();
    filter.doFilter(
        request("GET", "/v1/matches/active", "Bearer " + token(claims())),
        firstResponse,
        (req, res) -> {});
    assertThat(firstResponse.getStatus()).isEqualTo(200);

    MockHttpServletResponse secondResponse = new MockHttpServletResponse();
    AtomicBoolean chainCalled = new AtomicBoolean();
    filter.doFilter(
        request("GET", "/v1/matches/active", "Bearer " + token(claims())),
        secondResponse,
        (req, res) -> chainCalled.set(true));

    assertThat(chainCalled).isFalse();
    assertThat(secondResponse.getStatus()).isEqualTo(429);
    assertThat(secondResponse.getHeader("Retry-After")).isEqualTo("60");
    assertThat(secondResponse.getHeader("RateLimit-Limit")).isEqualTo("1");
    assertThat(secondResponse.getHeader("RateLimit-Remaining")).isEqualTo("0");
    assertThat(secondResponse.getHeader("RateLimit-Reset")).isEqualTo("60");
    assertThat(secondResponse.getContentAsString())
        .contains("\"errorCode\":\"RATE_LIMIT_EXCEEDED\"")
        .contains("https://engine.gnovoab.com/errors/rate-limit-exceeded");
  }

  @Test
  @DisplayName(
      "passes through when snapshot toggle is disabled or the path is not a snapshot route")
  void passesThroughWhenDisabledOrUnrelatedPath() throws Exception {
    AtomicBoolean chainCalled = new AtomicBoolean();
    FilterChain chain = (req, res) -> chainCalled.set(true);

    filter(false, 2)
        .doFilter(
            request("GET", "/v1/matches/active", NullValues.nullString()),
            new MockHttpServletResponse(),
            chain);
    assertThat(chainCalled).isTrue();

    chainCalled.set(false);
    filter(true, 2)
        .doFilter(
            request("GET", "/actuator/health", NullValues.nullString()),
            new MockHttpServletResponse(),
            chain);
    assertThat(chainCalled).isTrue();
  }

  @Test
  @DisplayName("contains verifier and rate-limiter exceptions as contained 401 responses")
  void containsCollaboratorExceptions() throws Exception {
    SnapshotProperties props = properties(true, 2);
    SnapshotReaderVerifier throwingVerifier = mock(SnapshotReaderVerifier.class);
    when(throwingVerifier.verify(any())).thenThrow(new IllegalStateException("boom"));
    SnapshotReaderAuthFilter verifierThrows =
        new SnapshotReaderAuthFilter(
            props, throwingVerifier, new SnapshotRateLimiter(props, clock), errors, MAPPER);
    MockHttpServletResponse response = new MockHttpServletResponse();
    verifierThrows.doFilter(
        request("GET", "/v1/matches/active", "Bearer x"), response, (req, res) -> {});

    assertThat(response.getStatus()).isEqualTo(401);
    assertThat(response.getContentAsString()).contains("\"errorCode\":\"UNAUTHORIZED\"");

    SnapshotRateLimiter throwingLimiter = mock(SnapshotRateLimiter.class);
    when(throwingLimiter.tryAcquire(any())).thenThrow(new IllegalStateException("boom"));
    SnapshotReaderAuthFilter limiterThrows =
        new SnapshotReaderAuthFilter(
            props, new SnapshotReaderVerifier(props, clock), throwingLimiter, errors, MAPPER);
    MockHttpServletResponse limiterResponse = new MockHttpServletResponse();
    limiterThrows.doFilter(
        request("GET", "/v1/matches/active", "Bearer " + token(claims())),
        limiterResponse,
        (req, res) -> {});

    assertThat(limiterResponse.getStatus()).isEqualTo(401);
  }
}
