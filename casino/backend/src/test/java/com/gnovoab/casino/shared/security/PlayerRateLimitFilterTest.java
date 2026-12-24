package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.shared.web.RateLimitProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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

@DisplayName("PlayerRateLimitFilter Unit & Concurrency Tests (AC-NFR-1, board #34)")
class PlayerRateLimitFilterTest {

  private static final Instant WINDOW_1 = Instant.parse("2026-12-11T12:00:00Z");
  private static final CorsProperties DEV_CORS =
      new CorsProperties(List.of("http://localhost:5173"), true, false);
  private static final UUID PLAYER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID OTHER_PLAYER_ID =
      UUID.fromString("22222222-2222-2222-2222-222222222222");

  @AfterEach
  void clearSecurityContext() {
    SecurityContextHolder.clearContext();
  }

  private static RateLimitProperties properties(boolean enabled) {
    return new RateLimitProperties(enabled, 5, 5, 20, 20, 60, 5, 30, 5);
  }

  private static PlayerRateLimitFilter filter(boolean enabled, Clock clock) {
    return new PlayerRateLimitFilter(properties(enabled), DEV_CORS, clock);
  }

  private static void authenticate(UUID playerId) {
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                new AuthenticatedPlayer(playerId, "player"),
                null,
                List.of(new SimpleGrantedAuthority("ROLE_PLAYER"))));
  }

  private static MockHttpServletRequest post(String path) {
    return new MockHttpServletRequest("POST", path);
  }

  @Test
  @DisplayName(
      "AC-NFR-1: deposits and withdrawals share a 30/min per-player budget, then 429 with"
          + " Retry-After, ProblemDetail, and RateLimit headers")
  void walletMutationsShare30PerMinuteBudgetThenReject() throws Exception {
    authenticate(PLAYER_ID);
    PlayerRateLimitFilter filter = filter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    AtomicInteger chainCalls = new AtomicInteger();

    for (int i = 0; i < 30; i++) {
      MockHttpServletRequest req =
          post(i % 2 == 0 ? "/v1/wallets/me/deposits" : "/v1/wallets/me/withdrawals");
      MockHttpServletResponse res = new MockHttpServletResponse();
      filter.doFilter(req, res, (request, response) -> chainCalls.incrementAndGet());
      assertThat(res.getStatus()).isEqualTo(HttpStatus.OK.value());
      assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_LIMIT)).isEqualTo("30");
      assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_REMAINING))
          .isEqualTo(String.valueOf(29 - i));
      assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_RESET)).isEqualTo("60");
      assertThat(res.getHeader(HttpHeaders.RETRY_AFTER)).isNull();
    }

    MockHttpServletRequest blocked = post("/v1/wallets/me/withdrawals");
    blocked.addHeader(HttpHeaders.ORIGIN, "http://localhost:5173");
    MockHttpServletResponse res = new MockHttpServletResponse();
    filter.doFilter(blocked, res, (request, response) -> chainCalls.incrementAndGet());

    assertThat(res.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    assertThat(res.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(res.getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("60");
    assertThat(res.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_LIMIT)).isEqualTo("30");
    assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_REMAINING)).isEqualTo("0");
    assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_RESET)).isEqualTo("60");
    assertThat(res.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .isEqualTo("http://localhost:5173");
    assertThat(res.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS)).isEqualTo("true");
    assertThat(res.getHeader(HttpHeaders.VARY)).isEqualTo(HttpHeaders.ORIGIN);
    assertThat(res.getContentAsString())
        .contains("\"type\":\"https://casino.gnovoab.com/errors/rate-limit-exceeded\"")
        .contains("\"title\":\"Too Many Requests\"")
        .contains("\"status\":429")
        .contains("\"errorCode\":\"RATE_LIMIT_EXCEEDED\"");
    assertThat(chainCalls.get()).isEqualTo(30);
  }

  @Test
  @DisplayName(
      "AC-NFR-1: self-exclusion is limited to 5/min per player with headers on 201 and 429 on the"
          + " 6th request")
  void selfExclusionLimitedTo5PerMinute() throws Exception {
    authenticate(PLAYER_ID);
    PlayerRateLimitFilter filter = filter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    AtomicInteger chainCalls = new AtomicInteger();

    FilterChain chain =
        (request, response) -> {
          chainCalls.incrementAndGet();
          ((HttpServletResponse) response).setStatus(HttpStatus.CREATED.value());
        };
    for (int i = 0; i < 5; i++) {
      MockHttpServletResponse res = new MockHttpServletResponse();
      filter.doFilter(post("/v1/players/me/self-exclusions"), res, chain);
      assertThat(res.getStatus()).isEqualTo(HttpStatus.CREATED.value());
      assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_LIMIT)).isEqualTo("5");
      assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_REMAINING))
          .isEqualTo(String.valueOf(4 - i));
      assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_RESET)).isEqualTo("60");
    }

    MockHttpServletResponse blocked = new MockHttpServletResponse();
    filter.doFilter(post("/v1/players/me/self-exclusions"), blocked, chain);

    assertThat(blocked.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    assertThat(blocked.getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("60");
    assertThat(blocked.getHeader(PlayerRateLimitFilter.HEADER_LIMIT)).isEqualTo("5");
    assertThat(blocked.getHeader(PlayerRateLimitFilter.HEADER_REMAINING)).isEqualTo("0");
    assertThat(blocked.getContentAsString()).contains("RATE_LIMIT_EXCEEDED");
    assertThat(chainCalls.get()).isEqualTo(5);
  }

  @Test
  @DisplayName("Percent-encoded paths share the canonical per-player bucket")
  void percentEncodedPathsShareCanonicalBucket() throws Exception {
    authenticate(PLAYER_ID);
    PlayerRateLimitFilter filter = filter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    FilterChain passThrough = (request, response) -> {};

    for (int i = 0; i < 30; i++) {
      MockHttpServletResponse res = new MockHttpServletResponse();
      filter.doFilter(post("/v1/wallets/me/%64eposits"), res, passThrough);
      assertThat(res.getStatus()).isEqualTo(HttpStatus.OK.value());
    }
    MockHttpServletResponse blockedWallet = new MockHttpServletResponse();
    filter.doFilter(post("/v1/wallets/me/withdrawals"), blockedWallet, passThrough);
    assertThat(blockedWallet.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());

    // Self-exclusion has its own canonical bucket and encoded path maps to it.
    for (int i = 0; i < 5; i++) {
      MockHttpServletResponse res = new MockHttpServletResponse();
      filter.doFilter(post("/v1/players/me/%73elf-exclusions"), res, passThrough);
      assertThat(res.getStatus()).isEqualTo(HttpStatus.OK.value());
    }
    MockHttpServletResponse blockedSelfExclusion = new MockHttpServletResponse();
    filter.doFilter(post("/v1/players/me/self-exclusions"), blockedSelfExclusion, passThrough);
    assertThat(blockedSelfExclusion.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
  }

  @Test
  @DisplayName("Players and route families have independent budgets")
  void playersAndRouteFamiliesAreIndependent() throws Exception {
    PlayerRateLimitFilter filter = filter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    FilterChain passThrough = (request, response) -> {};

    authenticate(PLAYER_ID);
    for (int i = 0; i < 31; i++) {
      filter.doFilter(post("/v1/wallets/me/deposits"), new MockHttpServletResponse(), passThrough);
    }

    authenticate(OTHER_PLAYER_ID);
    MockHttpServletResponse otherPlayer = new MockHttpServletResponse();
    filter.doFilter(post("/v1/wallets/me/deposits"), otherPlayer, passThrough);
    assertThat(otherPlayer.getStatus()).isEqualTo(HttpStatus.OK.value());
    assertThat(otherPlayer.getHeader(PlayerRateLimitFilter.HEADER_REMAINING)).isEqualTo("29");

    // Same player: wallet budget exhaustion does not consume the self-exclusion budget.
    authenticate(PLAYER_ID);
    MockHttpServletResponse selfExclusion = new MockHttpServletResponse();
    filter.doFilter(post("/v1/players/me/self-exclusions"), selfExclusion, passThrough);
    assertThat(selfExclusion.getStatus()).isEqualTo(HttpStatus.OK.value());
    assertThat(selfExclusion.getHeader(PlayerRateLimitFilter.HEADER_LIMIT)).isEqualTo("5");
    assertThat(selfExclusion.getHeader(PlayerRateLimitFilter.HEADER_REMAINING)).isEqualTo("4");
  }

  @Test
  @DisplayName(
      "401/403 ordering: unauthenticated, anonymous, and unverified principals pass through"
          + " without charging a budget or writing headers")
  void unverifiedPrincipalsPassThroughWithoutChargingBudget() throws Exception {
    PlayerRateLimitFilter filter = filter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    AtomicInteger chainCalls = new AtomicInteger();
    FilterChain chain = (request, response) -> chainCalls.incrementAndGet();

    MockHttpServletResponse noAuth = new MockHttpServletResponse();
    filter.doFilter(post("/v1/wallets/me/deposits"), noAuth, chain);
    assertThat(noAuth.getStatus()).isEqualTo(HttpStatus.OK.value());
    assertThat(noAuth.getHeader(PlayerRateLimitFilter.HEADER_LIMIT)).isNull();

    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken("anonymousUser", null, List.of()));
    MockHttpServletResponse anonymous = new MockHttpServletResponse();
    filter.doFilter(post("/v1/wallets/me/deposits"), anonymous, chain);
    assertThat(anonymous.getStatus()).isEqualTo(HttpStatus.OK.value());
    assertThat(anonymous.getHeader(PlayerRateLimitFilter.HEADER_LIMIT)).isNull();

    UsernamePasswordAuthenticationToken unverified =
        new UsernamePasswordAuthenticationToken(
            new AuthenticatedPlayer(PLAYER_ID, "player"), null, List.of());
    unverified.setAuthenticated(false);
    SecurityContextHolder.getContext().setAuthentication(unverified);
    MockHttpServletResponse notAuthenticated = new MockHttpServletResponse();
    filter.doFilter(post("/v1/players/me/self-exclusions"), notAuthenticated, chain);
    assertThat(notAuthenticated.getHeader(PlayerRateLimitFilter.HEADER_LIMIT)).isNull();

    assertThat(chainCalls.get()).isEqualTo(3);
    assertThat(filter.trackedBucketCount()).isZero();

    // The skipped requests did not consume the player's budget.
    authenticate(PLAYER_ID);
    MockHttpServletResponse authenticated = new MockHttpServletResponse();
    filter.doFilter(post("/v1/wallets/me/deposits"), authenticated, chain);
    assertThat(authenticated.getHeader(PlayerRateLimitFilter.HEADER_REMAINING)).isEqualTo("29");
  }

  @Test
  @DisplayName("Disabled rate limiting passes through without headers or counters")
  void disabledPassesThroughWithoutHeadersOrCounters() throws Exception {
    authenticate(PLAYER_ID);
    PlayerRateLimitFilter filter = filter(false, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    AtomicInteger chainCalls = new AtomicInteger();

    for (int i = 0; i < 40; i++) {
      MockHttpServletResponse res = new MockHttpServletResponse();
      filter.doFilter(
          post("/v1/wallets/me/deposits"),
          res,
          (request, response) -> chainCalls.incrementAndGet());
      assertThat(res.getStatus()).isEqualTo(HttpStatus.OK.value());
      assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_LIMIT)).isNull();
    }

    assertThat(chainCalls.get()).isEqualTo(40);
    assertThat(filter.trackedBucketCount()).isZero();
  }

  @Test
  @DisplayName("Non-POST and non-wallet/self-exclusion routes pass through untouched")
  void nonMatchingRoutesAndMethodsPassThrough() throws Exception {
    authenticate(PLAYER_ID);
    PlayerRateLimitFilter filter = filter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    AtomicInteger chainCalls = new AtomicInteger();
    FilterChain chain = (request, response) -> chainCalls.incrementAndGet();

    List<MockHttpServletRequest> requests =
        List.of(
            new MockHttpServletRequest("GET", "/v1/wallets/me/deposits"),
            new MockHttpServletRequest("GET", "/v1/players/me/self-exclusions"),
            post("/v1/wallets/me"),
            post("/v1/auth/login"),
            post("/v1/elsewhere"));
    for (MockHttpServletRequest req : requests) {
      MockHttpServletResponse res = new MockHttpServletResponse();
      filter.doFilter(req, res, chain);
      assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_LIMIT)).isNull();
    }

    assertThat(chainCalls.get()).isEqualTo(requests.size());
    assertThat(filter.trackedBucketCount()).isZero();
  }

  @Test
  @DisplayName("Downstream business/validation errors keep the RateLimit-* headers")
  void downstreamErrorsKeepRateLimitHeaders() throws Exception {
    authenticate(PLAYER_ID);
    PlayerRateLimitFilter filter = filter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilter(
        post("/v1/wallets/me/deposits"),
        res,
        (request, response) -> {
          HttpServletResponse httpResponse = (HttpServletResponse) response;
          httpResponse.setStatus(HttpStatus.UNPROCESSABLE_ENTITY.value());
          httpResponse.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
          httpResponse.getWriter().write("{\"errorCode\":\"INSUFFICIENT_FUNDS\"}");
        });

    assertThat(res.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.value());
    assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_LIMIT)).isEqualTo("30");
    assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_REMAINING)).isEqualTo("29");
    assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_RESET)).isEqualTo("60");
    assertThat(res.getContentAsString()).contains("INSUFFICIENT_FUNDS");
  }

  @Test
  @DisplayName("Malformed percent-encoding fails closed with 400 ProblemDetail and no chain call")
  void malformedPercentEncodingReturns400() throws Exception {
    authenticate(PLAYER_ID);
    PlayerRateLimitFilter filter = filter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    FilterChain chain = mock(FilterChain.class);
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilter(post("/v1/wallets/me/%ZZ"), res, chain);

    assertThat(res.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
    assertThat(res.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(res.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(res.getContentAsString()).contains("MALFORMED_REQUEST_PATH");
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName("Window rollover resets the budget, reflects reset seconds, and evicts old buckets")
  void windowRolloverResetsAndEvicts() throws Exception {
    MutableClock clock = new MutableClock(WINDOW_1.plusSeconds(45));
    authenticate(PLAYER_ID);
    PlayerRateLimitFilter filter = filter(true, clock);
    FilterChain passThrough = (request, response) -> {};

    for (int i = 0; i < 30; i++) {
      MockHttpServletResponse res = new MockHttpServletResponse();
      filter.doFilter(post("/v1/wallets/me/deposits"), res, passThrough);
      assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_RESET)).isEqualTo("15");
    }
    MockHttpServletResponse blocked = new MockHttpServletResponse();
    filter.doFilter(post("/v1/wallets/me/deposits"), blocked, passThrough);
    assertThat(blocked.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    assertThat(blocked.getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("15");

    authenticate(OTHER_PLAYER_ID);
    filter.doFilter(post("/v1/wallets/me/deposits"), new MockHttpServletResponse(), passThrough);
    assertThat(filter.trackedBucketCount()).isEqualTo(2);

    clock.setInstant(WINDOW_1.plusSeconds(60));
    authenticate(PLAYER_ID);
    MockHttpServletResponse nextWindow = new MockHttpServletResponse();
    filter.doFilter(post("/v1/wallets/me/deposits"), nextWindow, passThrough);
    assertThat(nextWindow.getStatus()).isEqualTo(HttpStatus.OK.value());
    assertThat(nextWindow.getHeader(PlayerRateLimitFilter.HEADER_REMAINING)).isEqualTo("29");
    assertThat(nextWindow.getHeader(PlayerRateLimitFilter.HEADER_RESET)).isEqualTo("60");
    assertThat(filter.trackedBucketCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("reset() clears all counters")
  void resetClearsCounters() throws Exception {
    authenticate(PLAYER_ID);
    PlayerRateLimitFilter filter = filter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    FilterChain passThrough = (request, response) -> {};
    for (int i = 0; i < 30; i++) {
      filter.doFilter(post("/v1/wallets/me/deposits"), new MockHttpServletResponse(), passThrough);
    }

    filter.reset();

    MockHttpServletResponse res = new MockHttpServletResponse();
    filter.doFilter(post("/v1/wallets/me/deposits"), res, passThrough);
    assertThat(res.getStatus()).isEqualTo(HttpStatus.OK.value());
    assertThat(res.getHeader(PlayerRateLimitFilter.HEADER_REMAINING)).isEqualTo("29");
  }

  @Test
  @DisplayName("SEC-4: bucket keys are per-process HMAC digests and never contain the player UUID")
  void playerKeyIsProcessScopedHmac() throws Exception {
    Clock clock = Clock.fixed(WINDOW_1, ZoneOffset.UTC);
    PlayerRateLimitFilter first = filter(true, clock);
    PlayerRateLimitFilter second = filter(true, clock);

    String key = first.playerKey(PLAYER_ID);

    assertThat(key).matches("[0-9a-f]{64}").doesNotContain(PLAYER_ID.toString());
    String unsaltedSha256 =
        HexFormat.of()
            .formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(PLAYER_ID.toString().getBytes(StandardCharsets.UTF_8)));
    assertThat(key).isNotEqualTo(unsaltedSha256).isNotEqualTo(second.playerKey(PLAYER_ID));
    assertThat(key).isEqualTo(first.playerKey(PLAYER_ID));
  }

  @Test
  @DisplayName(
      "Throwing counter clock is contained as RFC 7807 503 with CORS and no chain continuation")
  void throwingCounterClockReturns503WithoutChain() throws Exception {
    Clock throwingClock = mock(Clock.class);
    when(throwingClock.instant()).thenThrow(new IllegalStateException("clock-store secret-detail"));
    PlayerRateLimitFilter throwingFilter = filter(true, throwingClock);
    authenticate(PLAYER_ID);
    MockHttpServletRequest req = post("/v1/wallets/me/deposits");
    req.addHeader(HttpHeaders.ORIGIN, "http://localhost:5173");
    MockHttpServletResponse res = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    throwingFilter.doFilter(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
    assertThat(res.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(res.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(res.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .isEqualTo("http://localhost:5173");
    assertThat(res.getHeader(HttpHeaders.VARY)).contains(HttpHeaders.ORIGIN);
    assertThat(res.getContentAsString())
        .contains("\"status\":503")
        .contains("\"errorCode\":\"SERVICE_UNAVAILABLE\"")
        .doesNotContain("secret-detail")
        .doesNotContain("IllegalStateException");
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName("Concurrent burst of 45 wallet mutations allows exactly 30 and rejects 15")
  void concurrentBurstAllowsExactLimit() throws Exception {
    PlayerRateLimitFilter filter = filter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    int threads = 45;
    CyclicBarrier barrier = new CyclicBarrier(threads);
    AtomicInteger allowed = new AtomicInteger();
    AtomicInteger rejected = new AtomicInteger();
    ConcurrentLinkedQueue<Throwable> unexpected = new ConcurrentLinkedQueue<>();
    try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
      List<Future<?>> futures = new ArrayList<>(threads);
      for (int i = 0; i < threads; i++) {
        futures.add(
            pool.submit(() -> {
              authenticate(PLAYER_ID);
              try {
                barrier.await(10, TimeUnit.SECONDS);
                MockHttpServletRequest req = post("/v1/wallets/me/deposits");
                MockHttpServletResponse res = new MockHttpServletResponse();
                filter.doFilter(req, res, (request, response) -> allowed.incrementAndGet());
                if (res.getStatus() == HttpStatus.TOO_MANY_REQUESTS.value()) {
                  assertThat(res.getHeader(HttpHeaders.RETRY_AFTER)).isNotNull();
                  assertThat(res.getContentAsString()).contains("RATE_LIMIT_EXCEEDED");
                  rejected.incrementAndGet();
                } else if (res.getStatus() != HttpStatus.OK.value()) {
                  unexpected.add(new AssertionError("Unexpected status: " + res.getStatus()));
                }
              } catch (Throwable t) {
                unexpected.add(t);
              } finally {
                SecurityContextHolder.clearContext();
              }
            }));
      }
      for (Future<?> f : futures) {
        f.get(30, TimeUnit.SECONDS);
      }
    }

    assertThat(unexpected).isEmpty();
    assertThat(allowed.get()).isEqualTo(30);
    assertThat(rejected.get()).isEqualTo(15);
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
