package com.gnovoab.casino.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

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

  @Test
  @DisplayName(
      "H-1: Simultaneous burst of 10 register requests from same IP allows exact 5 and rejects"
          + " exact 5 with 429")
  void simultaneousBurstAllowsExactLimitAndRejectsExactExcess() throws Exception {
    RateLimitProperties properties = new RateLimitProperties(true, 5, 5, 20, 20, 60);
    RateLimitFilter filter = new RateLimitFilter(properties, Clock.fixed(WINDOW_1, ZoneOffset.UTC));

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
    RateLimitProperties properties = new RateLimitProperties(true, 5, 5, 20, 20, 60);
    RateLimitFilter filter = new RateLimitFilter(properties, mutableClock);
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
      "ADR-005 & AC-NFR-1: Rate-limits /v1/auth/refresh and /v1/auth/logout at 20 req/min per IP")
  void rateLimitsRefreshAndLogoutAtTwentyPerMinute() throws Exception {
    RateLimitProperties properties = new RateLimitProperties(true, 5, 5, 20, 20, 60);
    RateLimitFilter filter = new RateLimitFilter(properties, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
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

      MockHttpServletRequest req21 = new MockHttpServletRequest("POST", path);
      req21.setRemoteAddr("198.51.100.20");
      MockHttpServletResponse res21 = new MockHttpServletResponse();
      filter.doFilter(req21, res21, passThrough);
      assertThat(res21.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
      assertThat(res21.getHeader(HttpHeaders.RETRY_AFTER)).isNotNull();
      assertThat(res21.getHeader(RateLimitFilter.HEADER_REMAINING)).isEqualTo("0");
      assertThat(res21.getContentAsString()).contains("RATE_LIMIT_EXCEEDED");
    }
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
