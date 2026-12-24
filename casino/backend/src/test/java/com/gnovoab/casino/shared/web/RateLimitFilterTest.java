package com.gnovoab.casino.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.shared.security.CorsProperties;
import jakarta.servlet.FilterChain;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@DisplayName("RateLimitFilter Unit & Concurrency Tests (H-1, M-2)")
class RateLimitFilterTest {

  private static final Instant WINDOW_1 = Instant.parse("2026-12-11T12:00:00Z");
  private static final CorsProperties DEV_CORS =
      new CorsProperties(List.of("http://localhost:5173"), true, false);

  @Test
  @DisplayName(
      "H-1: Simultaneous burst of 10 register requests from same IP allows exact 5 and rejects"
          + " exact 5 with 429")
  void simultaneousBurstAllowsExactLimitAndRejectsExactExcess() throws Exception {
    RateLimitProperties properties = new RateLimitProperties(true, 5, 5, 20, 20, 60, 5, 30, 5);
    RateLimitFilter filter =
        new RateLimitFilter(properties, DEV_CORS, Clock.fixed(WINDOW_1, ZoneOffset.UTC));

    int threads = 10;
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch start = new CountDownLatch(1);
    AtomicInteger allowed = new AtomicInteger();
    AtomicInteger rejected = new AtomicInteger();
    ConcurrentLinkedQueue<Throwable> unexpected = new ConcurrentLinkedQueue<>();

    try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
      List<Future<?>> futures = new ArrayList<>(threads);
      for (int i = 0; i < threads; i++) {
        futures.add(
            pool.submit(() -> {
              ready.countDown();
              try {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                MockHttpServletRequest req =
                    new MockHttpServletRequest("POST", "/v1/auth/register");
                req.setRemoteAddr("198.51.100.10");
                MockHttpServletResponse res = new MockHttpServletResponse();
                FilterChain chain = (request, response) -> allowed.incrementAndGet();

                filter.doFilter(req, res, chain);

                assertThat(res.getHeader(RateLimitFilter.HEADER_LIMIT)).isEqualTo("5");
                assertThat(res.getHeader(RateLimitFilter.HEADER_REMAINING)).isNotNull();
                assertThat(res.getHeader(RateLimitFilter.HEADER_RESET)).isNotNull();
                if (res.getStatus() == HttpStatus.TOO_MANY_REQUESTS.value()) {
                  assertThat(res.getHeader(HttpHeaders.RETRY_AFTER)).isNotNull();
                  assertThat(res.getContentAsString()).contains("RATE_LIMIT_EXCEEDED");
                  rejected.incrementAndGet();
                } else if (res.getStatus() != HttpStatus.OK.value()) {
                  unexpected.add(new AssertionError("Unexpected status: " + res.getStatus()));
                }
              } catch (Throwable t) {
                unexpected.add(t);
              }
            }));
      }

      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      for (Future<?> f : futures) {
        f.get(15, TimeUnit.SECONDS);
      }
    }

    assertThat(unexpected).isEmpty();
    assertThat(allowed.get()).isEqualTo(5);
    assertThat(rejected.get()).isEqualTo(5);
  }

  @Test
  @DisplayName("M-2: Evicts expired window buckets on window rollover")
  void evictsExpiredWindowsOnRollover() throws Exception {
    MutableClock mutableClock = new MutableClock(WINDOW_1);
    RateLimitProperties properties = new RateLimitProperties(true, 5, 5, 20, 20, 60, 5, 30, 5);
    RateLimitFilter filter = new RateLimitFilter(properties, DEV_CORS, mutableClock);
    FilterChain passThrough = (req, res) -> {};

    for (String ip : List.of("203.0.113.1", "203.0.113.2", "203.0.113.3")) {
      MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/register");
      req.setRemoteAddr(ip);
      filter.doFilter(req, new MockHttpServletResponse(), passThrough);
    }
    assertThat(filter.trackedBucketCount()).isEqualTo(3);

    // Advance into the next 60-second window and send a request from a new IP.
    mutableClock.setInstant(WINDOW_1.plusSeconds(60));
    MockHttpServletRequest nextWindowReq = new MockHttpServletRequest("POST", "/v1/auth/register");
    nextWindowReq.setRemoteAddr("203.0.113.99");
    filter.doFilter(nextWindowReq, new MockHttpServletResponse(), passThrough);

    assertThat(filter.trackedBucketCount()).isEqualTo(1);
  }

  @Test
  @DisplayName(
      "ADR-005, AC-NFR-1, SEC-1 & SEC-5: Rate-limits /v1/auth/refresh and /v1/auth/logout at 20"
          + " req/min per IP, shares canonical bucket for percent-encoded paths, and emits"
          + " Vary/CORS headers on 429")
  void rateLimitsRefreshAndLogoutAtTwentyPerMinute() throws Exception {
    RateLimitProperties properties = new RateLimitProperties(true, 5, 5, 20, 20, 60, 5, 30, 5);
    RateLimitFilter filter =
        new RateLimitFilter(properties, DEV_CORS, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    FilterChain passThrough = (req, res) -> {};

    for (String path : List.of("/v1/auth/refresh", "/v1/auth/logout")) {
      for (int i = 0; i < 20; i++) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
        req.setRemoteAddr("198.51.100.20");
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, passThrough);
        assertThat(res.getStatus()).isEqualTo(HttpStatus.OK.value());
        assertThat(res.getHeader(RateLimitFilter.HEADER_LIMIT)).isEqualTo("20");
      }

      String encodedPath =
          path.equals("/v1/auth/refresh") ? "/v1/auth/%72efresh" : "/v1/auth/%6cogout";
      MockHttpServletRequest req21 = new MockHttpServletRequest("POST", encodedPath);
      req21.setRemoteAddr("198.51.100.20");
      req21.addHeader(HttpHeaders.ORIGIN, "http://localhost:5173");
      MockHttpServletResponse res21 = new MockHttpServletResponse();
      filter.doFilter(req21, res21, passThrough);
      assertThat(res21.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
      assertThat(res21.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
      assertThat(res21.getHeader(HttpHeaders.RETRY_AFTER)).isNotNull();
      assertThat(res21.getHeader(RateLimitFilter.HEADER_REMAINING)).isEqualTo("0");
      assertThat(res21.getHeader(HttpHeaders.VARY)).contains(HttpHeaders.ORIGIN);
      assertThat(res21.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
          .isEqualTo("http://localhost:5173");
      assertThat(res21.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS)).isEqualTo("true");
      assertThat(res21.getContentAsString()).contains("RATE_LIMIT_EXCEEDED");

      MockHttpServletRequest reqForeign = new MockHttpServletRequest("POST", path);
      reqForeign.setRemoteAddr("198.51.100.20");
      reqForeign.addHeader(HttpHeaders.ORIGIN, "https://evil.example");
      MockHttpServletResponse resForeign = new MockHttpServletResponse();
      filter.doFilter(reqForeign, resForeign, passThrough);
      assertThat(resForeign.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
      assertThat(resForeign.getHeader(HttpHeaders.VARY)).contains(HttpHeaders.ORIGIN);
      assertThat(resForeign.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isNull();
    }
  }

  @Test
  @DisplayName("SEC-1 & PD-1: Fails closed with 400 Bad Request on malformed percent-encoding")
  void failsClosedOnMalformedPercentEncoding() throws Exception {
    RateLimitProperties properties = new RateLimitProperties(true, 5, 5, 20, 20, 60, 5, 30, 5);
    RateLimitFilter filter =
        new RateLimitFilter(properties, DEV_CORS, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/%ZZ");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilter(req, res, (r, s) -> {});

    assertThat(res.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
    assertThat(res.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(res.getContentAsString()).contains("MALFORMED_REQUEST_PATH");
  }

  @Test
  @DisplayName("AC-NFR-1: filter enforces only the per-IP login limit and never reads the body")
  void loginFilterIsIpOnlyAndLeavesBodyUntouched() throws Exception {
    RateLimitFilter filter =
        new RateLimitFilter(
            new RateLimitProperties(true, 5, 5, 20, 20, 60, 2, 30, 5),
            DEV_CORS,
            Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    String json = "{\"identifier\":\"alice\",\"password\":\"WrongPass123!\"}";
    AtomicReference<String> seenBody = new AtomicReference<>();

    for (int i = 1; i <= 5; i++) {
      MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/login");
      req.setRemoteAddr("192.0.2.7");
      req.setContent(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      MockHttpServletResponse res = new MockHttpServletResponse();
      filter.doFilter(
          req,
          res,
          (request, response) ->
              seenBody.set(
                  new String(
                      request.getInputStream().readAllBytes(),
                      java.nio.charset.StandardCharsets.UTF_8)));
      assertThat(res.getStatus()).isEqualTo(HttpStatus.OK.value());
      // The per-account limit (2) is not applied here; headers report the per-IP limit only.
      assertThat(res.getHeader(RateLimitFilter.HEADER_LIMIT)).isEqualTo("5");
      assertThat(res.getHeader(RateLimitFilter.HEADER_REMAINING)).isEqualTo(String.valueOf(5 - i));
    }
    assertThat(seenBody.get()).isEqualTo(json);

    MockHttpServletRequest blocked = new MockHttpServletRequest("POST", "/v1/auth/login");
    blocked.setRemoteAddr("192.0.2.7");
    MockHttpServletResponse res = new MockHttpServletResponse();
    AtomicInteger reached = new AtomicInteger();
    filter.doFilter(blocked, res, (r, s) -> reached.incrementAndGet());
    assertThat(res.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    assertThat(res.getContentAsString()).contains("RATE_LIMIT_EXCEEDED");
    assertThat(reached.get()).isZero();
  }

  private static final class MutableClock extends Clock {
    private final AtomicReference<Instant> current;

    private MutableClock(Instant initial) {
      this.current = new AtomicReference<>(initial);
    }

    void setInstant(Instant instant) {
      this.current.set(instant);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Objects.requireNonNull(current.get());
    }
  }

  @Test
  @DisplayName(
      "TM-M2 & AC-WG-13: GET /.well-known/jwks.json is limited to 120 req/min per IP and emits"
          + " RateLimit-* plus Retry-After on the 121st")
  void rateLimitsJwksAt120PerMinute() throws Exception {
    RateLimitFilter filter =
        new RateLimitFilter(
            new RateLimitProperties(true, 5, 5, 20, 20, 60, 5, 30, 5),
            DEV_CORS,
            Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    FilterChain passThrough = (req, res) -> {};

    for (int i = 1; i <= 120; i++) {
      MockHttpServletRequest req = new MockHttpServletRequest("GET", "/.well-known/jwks.json");
      req.setRemoteAddr("198.51.100.77");
      MockHttpServletResponse res = new MockHttpServletResponse();
      filter.doFilter(req, res, passThrough);
      assertThat(res.getStatus()).isEqualTo(HttpStatus.OK.value());
      assertThat(res.getHeader(RateLimitFilter.HEADER_LIMIT)).isEqualTo("120");
      assertThat(res.getHeader(RateLimitFilter.HEADER_REMAINING))
          .isEqualTo(String.valueOf(120 - i));
    }

    MockHttpServletRequest blocked = new MockHttpServletRequest("GET", "/.well-known/jwks.json");
    blocked.setRemoteAddr("198.51.100.77");
    MockHttpServletResponse res = new MockHttpServletResponse();
    filter.doFilter(blocked, res, passThrough);

    assertThat(res.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    assertThat(res.getHeader(HttpHeaders.RETRY_AFTER)).isNotNull();
    assertThat(res.getHeader(RateLimitFilter.HEADER_REMAINING)).isEqualTo("0");
    assertThat(res.getContentAsString()).contains("RATE_LIMIT_EXCEEDED");
  }

  @Test
  @DisplayName(
      "WI-OC-04: Throwing counter clock is contained as RFC 7807 503 without invoking the filter"
          + " chain")
  void throwingCounterClockReturns503WithoutChain() throws Exception {
    Clock throwingClock = mock(Clock.class);
    when(throwingClock.instant()).thenThrow(new IllegalStateException("clock-store secret-detail"));
    RateLimitProperties properties = new RateLimitProperties(true, 5, 5, 20, 20, 60, 5, 30, 5);
    RateLimitFilter throwingFilter = new RateLimitFilter(properties, DEV_CORS, throwingClock);

    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/login");
    req.setRemoteAddr("198.51.100.10");
    req.addHeader(HttpHeaders.ORIGIN, "http://localhost:5173");
    MockHttpServletResponse res = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    throwingFilter.doFilter(req, res, chain);

    assertThat(res.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .isEqualTo("http://localhost:5173");
    assertThat(res.getHeader(HttpHeaders.VARY)).contains(HttpHeaders.ORIGIN);
    assertThat(res.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
    assertThat(res.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(res.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(res.getContentAsString())
        .contains("\"status\":503")
        .contains("\"errorCode\":\"SERVICE_UNAVAILABLE\"")
        .doesNotContain("secret-detail")
        .doesNotContain("IllegalStateException");
    verify(chain, never()).doFilter(any(), any());
  }
}
