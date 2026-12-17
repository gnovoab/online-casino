package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import jakarta.servlet.FilterChain;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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

@DisplayName("InternalRateLimitFilter Tests (TM-M1, ADR-006 D6)")
class InternalRateLimitFilterTest {

  private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  private InternalSecurityProperties properties;
  private InternalRateLimitFilter filter;

  @BeforeEach
  void setUp() {
    properties = properties(2, 2, 2, 2, 0.60);
    filter = new InternalRateLimitFilter(properties, CLOCK, 10);
    setPrincipal("slot-engine");
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName(
      "Separate per-service WAGER, PAYOUT, REFUND, and LOOKUP budgets return 429 + Retry-After")
  void separatePerServiceBudgets() throws Exception {
    String playerId = UUID.randomUUID().toString();
    for (int i = 0; i < 2; i++) {
      assertPasses("POST", "/v1/internal/wallets/" + playerId + "/wagers", 2);
    }
    assertRateLimited("POST", "/v1/internal/wallets/" + playerId + "/wagers");
    // PAYOUT budget for same serviceId is unaffected.
    assertPasses("POST", "/v1/internal/wallets/" + playerId + "/payouts", 2);
    assertPasses("POST", "/v1/internal/wallets/" + playerId + "/payouts", 2);
    assertRateLimited("POST", "/v1/internal/wallets/" + playerId + "/payouts");
    // REFUND budget for same serviceId is unaffected.
    assertPasses("POST", "/v1/internal/wallets/" + playerId + "/refunds", 2);
    assertPasses("POST", "/v1/internal/wallets/" + playerId + "/refunds", 2);
    assertRateLimited("POST", "/v1/internal/wallets/" + playerId + "/refunds");
    // LOOKUP budget for same serviceId is unaffected.
    assertPasses(
        "GET",
        "/v1/internal/wallets/"
            + playerId
            + "/ledger-entries?externalReferenceId=r&type=WAGER&gameId=classic-3reel",
        2);
    assertPasses(
        "GET",
        "/v1/internal/wallets/"
            + playerId
            + "/ledger-entries?externalReferenceId=r&type=WAGER&gameId=classic-3reel",
        2);
    assertRateLimited(
        "GET",
        "/v1/internal/wallets/"
            + playerId
            + "/ledger-entries?externalReferenceId=r&type=WAGER&gameId=classic-3reel");
  }

  @Test
  @DisplayName("Budgets are isolated per authenticated serviceId")
  void budgetsIsolatedPerService() throws Exception {
    String playerId = UUID.randomUUID().toString();
    assertPasses("POST", "/v1/internal/wallets/" + playerId + "/wagers", 2);
    assertPasses("POST", "/v1/internal/wallets/" + playerId + "/wagers", 2);
    assertRateLimited("POST", "/v1/internal/wallets/" + playerId + "/wagers");

    setPrincipal("other-service");
    assertPasses("POST", "/v1/internal/wallets/" + playerId + "/wagers", 2);
  }

  @Test
  @DisplayName("Unauthenticated or non-internal requests pass through unthrottled")
  void nonAuthenticatedRequestsPassThrough() throws Exception {
    SecurityContextHolder.clearContext();
    filter = new InternalRateLimitFilter(properties, CLOCK, 10);
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/v1/internal/wallets/" + UUID.randomUUID() + "/wagers");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    verify(chain).doFilter(request, response);
  }

  @Test
  @DisplayName("Semaphore bulkhead returns 503 when saturated, then recovers after release")
  void bulkheadReturns503WhenSaturated() throws Exception {
    InternalRateLimitFilter singlePermit =
        new InternalRateLimitFilter(properties(10, 10, 10, 10, 0.60), CLOCK, 1);
    String wagerPath = "/v1/internal/wallets/" + UUID.randomUUID() + "/wagers";
    AtomicInteger secondStatus = new AtomicInteger();

    MockHttpServletRequest firstReq = new MockHttpServletRequest("POST", wagerPath);
    MockHttpServletResponse firstRes = new MockHttpServletResponse();
    FilterChain nested =
        (req, res) -> {
          MockHttpServletRequest secondReq = new MockHttpServletRequest("POST", wagerPath);
          MockHttpServletResponse secondRes = new MockHttpServletResponse();
          try {
            singlePermit.doFilter(secondReq, secondRes, (r, s) -> {});
            secondStatus.set(secondRes.getStatus());
          } catch (Exception ex) {
            throw new RuntimeException(ex);
          }
        };
    singlePermit.doFilter(firstReq, firstRes, nested);
    assertThat(secondStatus.get()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());

    // After the first request releases its permit, a new request succeeds.
    MockHttpServletRequest afterReq = new MockHttpServletRequest("POST", wagerPath);
    MockHttpServletResponse afterRes = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    singlePermit.doFilter(afterReq, afterRes, chain);
    verify(chain).doFilter(afterReq, afterRes);
  }

  private void assertPasses(String method, String path, int expectedLimit) throws Exception {
    MockHttpServletRequest request = request(method, path);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    filter.doFilter(request, response, chain);
    verify(chain).doFilter(request, response);
    assertThat(response.getHeader("RateLimit-Limit")).isEqualTo(String.valueOf(expectedLimit));
  }

  private void assertRateLimited(String method, String path) throws Exception {
    MockHttpServletRequest request = request(method, path);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(response.getHeader(HttpHeaders.RETRY_AFTER)).isNotNull();
    assertThat(response.getHeader("RateLimit-Limit")).isNotNull();
    assertThat(response.getHeader("RateLimit-Remaining")).isEqualTo("0");
    assertThat(response.getHeader("RateLimit-Reset")).isNotNull();
    assertThat(response.getContentAsString()).contains("RATE_LIMIT_EXCEEDED");
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName("REFUND budget uses configured refund limit independently of other budgets")
  void refundUsesDedicatedConfiguredBudget() throws Exception {
    filter = new InternalRateLimitFilter(properties(10, 10, 10, 1, 0.60), CLOCK, 10);
    String playerId = UUID.randomUUID().toString();
    assertPasses("POST", "/v1/internal/wallets/" + playerId + "/refunds", 1);
    assertRateLimited("POST", "/v1/internal/wallets/" + playerId + "/refunds");
    assertPasses("POST", "/v1/internal/wallets/" + playerId + "/wagers", 10);
  }

  private static MockHttpServletRequest request(String method, String pathAndQuery) {
    int queryIndex = pathAndQuery.indexOf('?');
    String path = queryIndex >= 0 ? pathAndQuery.substring(0, queryIndex) : pathAndQuery;
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    if (queryIndex >= 0) {
      request.setQueryString(pathAndQuery.substring(queryIndex + 1));
    }
    return request;
  }

  private static InternalSecurityProperties properties(
      int wagerLimit, int payoutLimit, int lookupLimit, int refundLimit, double poolRatio) {
    return new InternalSecurityProperties(
        true,
        "casino-wallet-internal",
        300,
        30,
        false,
        wagerLimit,
        payoutLimit,
        lookupLimit,
        refundLimit,
        8192,
        poolRatio,
        Map.of());
  }

  private static void setPrincipal(String serviceId) {
    AuthenticatedService principal =
        new AuthenticatedService(
            serviceId,
            UUID.randomUUID().toString(),
            Set.of("classic-3reel"),
            new BigDecimal("10000.00"),
            new BigDecimal("1000000.00"));
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                principal,
                null,
                java.util.List.of(new SimpleGrantedAuthority("ROLE_GAME_SERVICE"))));
  }
}
