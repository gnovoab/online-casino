package com.gnovoab.casino.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@DisplayName("RateLimitFilter Unit & Concurrency Tests (H-1, M-2)")
class RateLimitFilterTest {

  private static final Instant WINDOW_1 = Instant.parse("2026-12-11T12:00:00Z");
  private static final CorsProperties DEV_CORS =
      new CorsProperties(List.of("http://localhost:5173"), true);

  @Test
  @DisplayName(
      "H-1: Simultaneous burst of 10 register requests from same IP allows exact 5 and rejects"
          + " exact 5 with 429")
  void simultaneousBurstAllowsExactLimitAndRejectsExactExcess() throws Exception {
    RateLimitProperties properties = new RateLimitProperties(true, 5, 5, 20, 20, 60, 5);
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
    RateLimitProperties properties = new RateLimitProperties(true, 5, 5, 20, 20, 60, 5);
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
    RateLimitProperties properties = new RateLimitProperties(true, 5, 5, 20, 20, 60, 5);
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
    RateLimitProperties properties = new RateLimitProperties(true, 5, 5, 20, 20, 60, 5);
    RateLimitFilter filter =
        new RateLimitFilter(properties, DEV_CORS, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/%ZZ");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilter(req, res, (r, s) -> {});

    assertThat(res.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
    assertThat(res.getContentAsString()).contains("MALFORMED_REQUEST_PATH");
  }

  private static MockHttpServletRequest loginRequest(String ip, String identifier) {
    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/login");
    req.setRemoteAddr(ip);
    req.setContentType("application/json");
    req.setContent(
        ("{\"identifier\":\"" + identifier + "\",\"password\":\"WrongPass123!\"}")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    return req;
  }

  private static MockHttpServletResponse doLogin(
      RateLimitFilter filter, String ip, String identifier, AtomicReference<String> seenBody)
      throws Exception {
    MockHttpServletRequest req = loginRequest(ip, identifier);
    MockHttpServletResponse res = new MockHttpServletResponse();
    filter.doFilter(
        req,
        res,
        (request, response) ->
            seenBody.set(
                new String(
                    request.getInputStream().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8)));
    return res;
  }

  @Test
  @DisplayName("AC-NFR-1: 6th login for one account is 429 even when each request has a new IP")
  void perAccountLimitAppliesAcrossIps() throws Exception {
    RateLimitFilter filter =
        new RateLimitFilter(
            new RateLimitProperties(true, 5, 5, 20, 20, 60, 5),
            DEV_CORS,
            Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    AtomicReference<String> body = new AtomicReference<>();

    for (int i = 1; i <= 5; i++) {
      MockHttpServletResponse res = doLogin(filter, "198.51.100." + i, "Victim@Example.com", body);
      assertThat(res.getStatus()).isEqualTo(HttpStatus.OK.value());
      assertThat(res.getHeader(RateLimitFilter.HEADER_LIMIT)).isEqualTo("5");
      assertThat(res.getHeader(RateLimitFilter.HEADER_REMAINING)).isEqualTo(String.valueOf(5 - i));
    }

    MockHttpServletResponse blocked =
        doLogin(filter, "198.51.100.99", " victim@example.com ", body);
    assertThat(blocked.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    assertThat(blocked.getHeader(HttpHeaders.RETRY_AFTER)).isNotNull();
    assertThat(blocked.getHeader(RateLimitFilter.HEADER_REMAINING)).isEqualTo("0");
    assertThat(blocked.getHeader(RateLimitFilter.HEADER_RESET)).isNotNull();
    assertThat(blocked.getContentAsString()).contains("RATE_LIMIT_EXCEEDED");
    assertThat(blocked.getContentAsString()).doesNotContain("victim");
  }

  @Test
  @DisplayName("AC-NFR-1: another account from a fresh IP is not blocked by a different account")
  void otherAccountNotAffected() throws Exception {
    RateLimitFilter filter =
        new RateLimitFilter(
            new RateLimitProperties(true, 5, 5, 20, 20, 60, 5),
            DEV_CORS,
            Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    AtomicReference<String> body = new AtomicReference<>();
    for (int i = 1; i <= 6; i++) {
      doLogin(filter, "203.0.113." + i, "victim", body);
    }

    MockHttpServletResponse res = doLogin(filter, "203.0.113.50", "bystander", body);

    assertThat(res.getStatus()).isEqualTo(HttpStatus.OK.value());
  }

  @Test
  @DisplayName("AC-NFR-1: per-IP limit still wins first and does not consume account budget")
  void ipLimitCheckedFirstAndDoesNotConsumeAccountBudget() throws Exception {
    RateLimitFilter filter =
        new RateLimitFilter(
            new RateLimitProperties(true, 5, 5, 20, 20, 60, 5),
            DEV_CORS,
            Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    AtomicReference<String> body = new AtomicReference<>();
    for (int i = 0; i < 5; i++) {
      doLogin(filter, "192.0.2.1", "noisy-" + i, body);
    }

    assertThat(doLogin(filter, "192.0.2.1", "target", body).getStatus()).isEqualTo(429);
    // The rejected request must not have counted against "target": 5 more from other IPs pass.
    for (int i = 1; i <= 5; i++) {
      assertThat(doLogin(filter, "192.0.2." + (10 + i), "target", body).getStatus()).isEqualTo(200);
    }
  }

  @Test
  @DisplayName("AC-NFR-1: request body is fully replayed to the controller after inspection")
  void bodyReplayedDownstream() throws Exception {
    RateLimitFilter filter =
        new RateLimitFilter(
            new RateLimitProperties(true, 5, 5, 20, 20, 60, 5),
            DEV_CORS,
            Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    AtomicReference<String> body = new AtomicReference<>();

    doLogin(filter, "192.0.2.7", "alice", body);

    assertThat(body.get()).isEqualTo("{\"identifier\":\"alice\",\"password\":\"WrongPass123!\"}");
  }

  @Test
  @DisplayName("AC-NFR-1: oversized or malformed login bodies skip the account limit but pass on")
  void unparseableBodiesFallBackToIpLimitOnly() throws Exception {
    RateLimitFilter filter =
        new RateLimitFilter(
            new RateLimitProperties(true, 5, 5, 20, 20, 60, 5),
            DEV_CORS,
            Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    AtomicInteger reached = new AtomicInteger();
    FilterChain chain = (request, response) -> reached.incrementAndGet();

    MockHttpServletRequest malformed = new MockHttpServletRequest("POST", "/v1/auth/login");
    malformed.setRemoteAddr("192.0.2.20");
    malformed.setContent("{oops".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    filter.doFilter(malformed, new MockHttpServletResponse(), chain);

    MockHttpServletRequest huge = new MockHttpServletRequest("POST", "/v1/auth/login");
    huge.setRemoteAddr("192.0.2.21");
    huge.setContent(
        ("{\"identifier\":\"" + "a".repeat(9000) + "\"}")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    filter.doFilter(huge, new MockHttpServletResponse(), chain);

    assertThat(reached.get()).isEqualTo(2);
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
}
