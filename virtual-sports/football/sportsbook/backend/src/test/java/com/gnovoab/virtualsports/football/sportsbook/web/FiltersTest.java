package com.gnovoab.virtualsports.football.sportsbook.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.gnovoab.virtualsports.football.sportsbook.auth.AuthenticatedPlayer;
import com.gnovoab.virtualsports.football.sportsbook.auth.PlayerJwtAuthenticationFilter;
import com.gnovoab.virtualsports.football.sportsbook.auth.PlayerJwtVerifier;
import com.gnovoab.virtualsports.football.sportsbook.config.RateLimitProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("Sportsbook web filters correlation, no-store, trace and rate limiting")
@SuppressWarnings("NullAway")
class FiltersTest {

  private static final String BASE_URI = "https://online-casino.gnovoab.com/errors";
  private final JsonMapper jsonMapper = JsonMapper.builder().build();

  @AfterEach
  void clearSecurityContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("correlation filter echoes valid id, replaces invalid id, and sets no-store for /v1")
  void correlationFilterValidAndInvalid() throws Exception {
    CorrelationIdFilter filter = new CorrelationIdFilter(jsonMapper, BASE_URI);
    MockHttpServletRequest valid = new MockHttpServletRequest("GET", "/v1/matches");
    valid.addHeader("X-Correlation-Id", "corr-123");
    MockHttpServletResponse validResponse = new MockHttpServletResponse();
    filter.doFilter(valid, validResponse, new MockFilterChain());
    assertThat(validResponse.getHeader("X-Correlation-Id")).isEqualTo("corr-123");
    assertThat(validResponse.getHeader("Cache-Control")).isEqualTo("no-store");
    assertThat(valid.getAttribute(CorrelationIdFilter.CORRELATION_ATTRIBUTE)).isEqualTo("corr-123");

    MockHttpServletRequest invalid = new MockHttpServletRequest("GET", "/actuator/health");
    invalid.addHeader("X-Correlation-Id", "bad value!");
    MockHttpServletResponse invalidResponse = new MockHttpServletResponse();
    filter.doFilter(invalid, invalidResponse, new MockFilterChain());
    assertThat(invalidResponse.getHeader("X-Correlation-Id")).isNotEqualTo("bad value!");
    assertThat(invalidResponse.getHeader("Cache-Control")).isNull();
  }

  @Test
  @DisplayName("correlation filter propagates valid trace headers and ignores invalid ones")
  void correlationFilterTraceHeaders() throws Exception {
    CorrelationIdFilter filter = new CorrelationIdFilter(jsonMapper, BASE_URI);
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/bets");
    String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    request.addHeader("traceparent", traceparent);
    request.addHeader("tracestate", "gnovoab=engine");
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, new MockFilterChain());
    assertThat(request.getAttribute(CorrelationIdFilter.TRACEPARENT_ATTRIBUTE))
        .isEqualTo(traceparent);
    assertThat(request.getAttribute(CorrelationIdFilter.TRACESTATE_ATTRIBUTE))
        .isEqualTo("gnovoab=engine");

    MockHttpServletRequest invalid = new MockHttpServletRequest("GET", "/v1/bets");
    invalid.addHeader("traceparent", "not-a-traceparent");
    invalid.addHeader("tracestate", "x".repeat(513));
    filter.doFilter(invalid, new MockHttpServletResponse(), new MockFilterChain());
    assertThat(invalid.getAttribute(CorrelationIdFilter.TRACEPARENT_ATTRIBUTE)).isNull();
    assertThat(invalid.getAttribute(CorrelationIdFilter.TRACESTATE_ATTRIBUTE)).isNull();

    MockHttpServletRequest multiState = new MockHttpServletRequest("GET", "/v1/bets");
    multiState.addHeader("traceparent", traceparent);
    multiState.addHeader("tracestate", "gnovoab=engine,vendor=1");
    filter.doFilter(multiState, new MockHttpServletResponse(), new MockFilterChain());
    assertThat(multiState.getAttribute(CorrelationIdFilter.TRACESTATE_ATTRIBUTE))
        .isEqualTo("gnovoab=engine,vendor=1");

    for (String badTraceParent :
        List.of(
            "ff-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
            "00-00000000000000000000000000000000-00f067aa0ba902b7-01",
            "00-4bf92f3577b34da6a3ce929d0e0e4736-0000000000000000-01")) {
      MockHttpServletRequest badTrace = new MockHttpServletRequest("GET", "/v1/bets");
      badTrace.addHeader("traceparent", badTraceParent);
      filter.doFilter(badTrace, new MockHttpServletResponse(), new MockFilterChain());
      assertThat(badTrace.getAttribute(CorrelationIdFilter.TRACEPARENT_ATTRIBUTE)).isNull();
    }
    String thirtyThreeMembers =
        java.util.stream.IntStream.range(0, 33)
            .mapToObj(i -> "k" + i + "=v")
            .collect(java.util.stream.Collectors.joining(","));
    for (String badState :
        List.of("Bad=x", "a=", "a=1,,b=2", "a=1,a=2", thirtyThreeMembers, "a=1;b=2")) {
      MockHttpServletRequest badTraceState = new MockHttpServletRequest("GET", "/v1/bets");
      badTraceState.addHeader("tracestate", badState);
      filter.doFilter(badTraceState, new MockHttpServletResponse(), new MockFilterChain());
      assertThat(badTraceState.getAttribute(CorrelationIdFilter.TRACESTATE_ATTRIBUTE)).isNull();
    }
  }

  @Test
  @DisplayName("malformed paths produce leak-free 400 ProblemDetail and clean MDC")
  void malformedPathsAreContainedByFilters() throws Exception {
    CorrelationIdFilter correlation = new CorrelationIdFilter(jsonMapper, BASE_URI);
    MalformedPathRequest malformed = new MalformedPathRequest();
    MockHttpServletResponse correlationResponse = new MockHttpServletResponse();
    MockFilterChain correlationChain = new MockFilterChain();
    correlation.doFilter(malformed, correlationResponse, correlationChain);
    assertThat(correlationResponse.getStatus()).isEqualTo(400);
    assertThat(correlationResponse.getContentType()).startsWith("application/problem+json");
    assertThat(correlationResponse.getContentAsString())
        .contains("\"errorCode\":\"VALIDATION_ERROR\"");
    assertThat(correlationChain.getRequest()).isNull();
    assertThat(org.slf4j.MDC.get("traceId")).isNull();
    assertThat(org.slf4j.MDC.get("correlationId")).isNull();

    PlayerRateLimitFilter rateLimit =
        new PlayerRateLimitFilter(
            new PlayerRateLimiter(new RateLimitProperties(1, 1)),
            java.time.Clock.fixed(Instant.parse("2026-12-17T12:00:30Z"), java.time.ZoneOffset.UTC),
            jsonMapper,
            BASE_URI);
    MockHttpServletResponse rateResponse = new MockHttpServletResponse();
    MockFilterChain rateChain = new MockFilterChain();
    rateLimit.doFilter(new MalformedPathRequest(), rateResponse, rateChain);
    assertThat(rateResponse.getStatus()).isEqualTo(400);
    assertThat(rateResponse.getContentAsString()).contains("VALIDATION_ERROR");
    assertThat(rateChain.getRequest()).isNull();

    PlayerJwtAuthenticationFilter jwtFilter =
        new PlayerJwtAuthenticationFilter(mock(PlayerJwtVerifier.class), jsonMapper, BASE_URI);
    MockHttpServletResponse jwtResponse = new MockHttpServletResponse();
    MockFilterChain jwtChain = new MockFilterChain();
    jwtFilter.doFilter(new MalformedPathRequest(), jwtResponse, jwtChain);
    assertThat(jwtResponse.getStatus()).isEqualTo(400);
    assertThat(jwtResponse.getContentAsString()).contains("VALIDATION_ERROR");
    assertThat(jwtChain.getRequest()).isNull();
  }

  @Test
  @DisplayName("percent-encoded and hostile paths are decoded safely or contained as 400")
  void hostileEncodedPathsAreContained() throws Exception {
    CorrelationIdFilter filter = new CorrelationIdFilter(jsonMapper, BASE_URI);
    MockHttpServletRequest encoded = new MockHttpServletRequest("GET", "/v1/bets/%2e%2e/closed");
    MockHttpServletResponse encodedResponse = new MockHttpServletResponse();
    MockFilterChain encodedChain = new MockFilterChain();
    filter.doFilter(encoded, encodedResponse, encodedChain);
    assertThat(encodedResponse.getHeader("Cache-Control")).isEqualTo("no-store");
    assertThat(encodedResponse.getHeader("X-Correlation-Id")).isNotBlank();
    assertThat(encodedChain.getRequest()).isNotNull();

    MockHttpServletRequest hostile =
        new MockHttpServletRequest("GET", "/v1/bets") {
          @Override
          public String getRequestURI() {
            throw new IllegalArgumentException("malformed percent encoding");
          }
        };
    MockHttpServletResponse hostileResponse = new MockHttpServletResponse();
    MockFilterChain hostileChain = new MockFilterChain();
    filter.doFilter(hostile, hostileResponse, hostileChain);
    assertThat(hostileResponse.getStatus()).isEqualTo(400);
    assertThat(hostileResponse.getContentAsString()).contains("VALIDATION_ERROR");
    assertThat(hostileChain.getRequest()).isNull();
  }

  @Test
  @DisplayName("request body limit rejects oversized Content-Length and chunked bodies")
  void requestBodyLimitEnforcesCap() throws Exception {
    RequestBodyLimitFilter filter = new RequestBodyLimitFilter(jsonMapper, BASE_URI);
    byte[] exact =
        "a".repeat(RequestBodyLimitFilter.MAX_BET_BODY_BYTES).getBytes(StandardCharsets.UTF_8);
    MockHttpServletRequest okRequest = new MockHttpServletRequest("POST", "/v1/bets");
    okRequest.setContent(exact);
    MockHttpServletResponse okResponse = new MockHttpServletResponse();
    MockFilterChain okChain = new MockFilterChain();
    filter.doFilter(okRequest, okResponse, okChain);
    assertThat(okChain.getRequest()).isNotNull();
    HttpServletRequest cached = (HttpServletRequest) okChain.getRequest();
    assertThat(cached.getInputStream().readAllBytes()).hasSize(exact.length);
    assertThat(cached.getContentLengthLong()).isEqualTo(exact.length);

    byte[] tooLarge =
        "a".repeat(RequestBodyLimitFilter.MAX_BET_BODY_BYTES + 1).getBytes(StandardCharsets.UTF_8);
    MockHttpServletRequest oversized = new MockHttpServletRequest("POST", "/v1/bets");
    oversized.setContent(tooLarge);
    MockHttpServletResponse oversizedResponse = new MockHttpServletResponse();
    MockFilterChain oversizedChain = new MockFilterChain();
    filter.doFilter(oversized, oversizedResponse, oversizedChain);
    assertThat(oversizedResponse.getStatus()).isEqualTo(400);
    assertThat(oversizedResponse.getContentAsString()).contains("Request body is too large");
    assertThat(oversizedChain.getRequest()).isNull();

    MockHttpServletRequest declaredLarge =
        new MockHttpServletRequest("POST", "/v1/bets") {
          @Override
          public long getContentLengthLong() {
            return RequestBodyLimitFilter.MAX_BET_BODY_BYTES + 1L;
          }
        };
    declaredLarge.setContent("{}".getBytes(StandardCharsets.UTF_8));
    MockHttpServletResponse declaredResponse = new MockHttpServletResponse();
    MockFilterChain declaredChain = new MockFilterChain();
    filter.doFilter(declaredLarge, declaredResponse, declaredChain);
    assertThat(declaredResponse.getStatus()).isEqualTo(400);
    assertThat(declaredChain.getRequest()).isNull();

    MockHttpServletRequest chunked =
        new MockHttpServletRequest("POST", "/v1/bets") {
          @Override
          public long getContentLengthLong() {
            return -1L;
          }

          @Override
          public int getContentLength() {
            return -1;
          }
        };
    chunked.setContent(tooLarge);
    MockHttpServletResponse chunkedResponse = new MockHttpServletResponse();
    MockFilterChain chunkedChain = new MockFilterChain();
    filter.doFilter(chunked, chunkedResponse, chunkedChain);
    assertThat(chunkedResponse.getStatus()).isEqualTo(400);
    assertThat(chunkedChain.getRequest()).isNull();

    MockHttpServletRequest other = new MockHttpServletRequest("GET", "/v1/matches");
    MockFilterChain otherChain = new MockFilterChain();
    filter.doFilter(other, new MockHttpServletResponse(), otherChain);
    assertThat(otherChain.getRequest()).isSameAs(other);
  }

  private static final class MalformedPathRequest extends MockHttpServletRequest {
    MalformedPathRequest() {
      super("GET", "/v1/bets");
    }

    @Override
    public String getRequestURI() {
      throw new IllegalArgumentException("malformed path");
    }
  }

  @Test
  @DisplayName("rate-limit filter skips non-v1 and unauthenticated requests and enforces buckets")
  void rateLimitFilterBuckets() throws Exception {
    PlayerRateLimiter limiter = new PlayerRateLimiter(new RateLimitProperties(1, 1));
    PlayerRateLimitFilter filter =
        new PlayerRateLimitFilter(
            limiter,
            java.time.Clock.fixed(Instant.parse("2026-12-17T12:00:30Z"), java.time.ZoneOffset.UTC),
            jsonMapper,
            "https://online-casino.gnovoab.com/errors");

    MockHttpServletRequest otherPath = new MockHttpServletRequest("GET", "/actuator/health");
    MockHttpServletResponse otherResponse = new MockHttpServletResponse();
    filter.doFilter(otherPath, otherResponse, new MockFilterChain());
    assertThat(otherResponse.getHeader("RateLimit-Limit")).isNull();

    MockHttpServletRequest unauth = new MockHttpServletRequest("GET", "/v1/matches");
    UnauthenticatedChain chain = new UnauthenticatedChain();
    filter.doFilter(unauth, new MockHttpServletResponse(), chain);
    assertThat(chain.invoked).isTrue();

    UUID playerId = UUID.randomUUID();
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                new AuthenticatedPlayer(playerId), null, List.of()));

    MockHttpServletRequest getRequest = new MockHttpServletRequest("GET", "/v1/matches");
    MockHttpServletResponse getResponse = new MockHttpServletResponse();
    MockFilterChain getChain = new MockFilterChain();
    filter.doFilter(getRequest, getResponse, getChain);
    assertThat(getResponse.getHeader("RateLimit-Limit")).isEqualTo("1");
    assertThat(getResponse.getHeader("RateLimit-Remaining")).isEqualTo("0");
    assertThat(getResponse.getHeader("RateLimit-Reset")).isEqualTo("30");

    MockHttpServletResponse secondResponse = new MockHttpServletResponse();
    MockFilterChain secondChain = new MockFilterChain();
    filter.doFilter(getRequest, secondResponse, secondChain);
    assertThat(secondResponse.getStatus()).isEqualTo(429);
    assertThat(secondResponse.getHeader("Retry-After")).isEqualTo("30");
    assertThat(secondResponse.getContentAsString()).contains("RATE_LIMIT_EXCEEDED");

    MockHttpServletRequest postRequest = new MockHttpServletRequest("POST", "/v1/bets");
    MockHttpServletResponse postResponse = new MockHttpServletResponse();
    MockFilterChain postChain = new MockFilterChain();
    filter.doFilter(postRequest, postResponse, postChain);
    assertThat(postResponse.getHeader("RateLimit-Limit")).isEqualTo("1");

    MockHttpServletRequest deleteRequest = new MockHttpServletRequest("DELETE", "/v1/bets");
    MockHttpServletResponse deleteResponse = new MockHttpServletResponse();
    MockFilterChain deleteChain = new MockFilterChain();
    filter.doFilter(deleteRequest, deleteResponse, deleteChain);
    assertThat(deleteResponse.getHeader("RateLimit-Limit")).isNull();
  }

  private static final class UnauthenticatedChain extends MockFilterChain {
    private boolean invoked;

    @Override
    public void doFilter(
        jakarta.servlet.ServletRequest request, jakarta.servlet.ServletResponse response) {
      invoked = true;
    }
  }
}
