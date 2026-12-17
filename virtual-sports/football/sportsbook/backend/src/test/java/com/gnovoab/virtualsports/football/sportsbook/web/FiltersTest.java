package com.gnovoab.virtualsports.football.sportsbook.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.sportsbook.auth.AuthenticatedPlayer;
import com.gnovoab.virtualsports.football.sportsbook.config.RateLimitProperties;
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

  private final JsonMapper jsonMapper = JsonMapper.builder().build();

  @AfterEach
  void clearSecurityContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("correlation filter echoes valid id, replaces invalid id, and sets no-store for /v1")
  void correlationFilterValidAndInvalid() throws Exception {
    CorrelationIdFilter filter = new CorrelationIdFilter();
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
    CorrelationIdFilter filter = new CorrelationIdFilter();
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
