package com.gnovoab.casino.shared.security;

import com.gnovoab.casino.shared.web.FixedWindowCounter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Rate limiting and bulkhead filter for internal wallet endpoints (/v1/internal/**). Runs in Chain
 * 1 only. Enforces per-serviceId budgets for wager, payout, and lookup endpoints. Also enforces a
 * semaphore bulkhead at 60% of HikariCP max pool size. NOT annotated with @Component — instantiated
 * directly in SecurityConfig to satisfy ArchUnit rule forbidding @Component/@Service on Filters in
 * {@code ..shared.security..}.
 */
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class InternalRateLimitFilter extends OncePerRequestFilter {

  private static final Logger LOG = LoggerFactory.getLogger(InternalRateLimitFilter.class);

  private static final String HEADER_LIMIT = "RateLimit-Limit";
  private static final String HEADER_REMAINING = "RateLimit-Remaining";
  private static final String HEADER_RESET = "RateLimit-Reset";

  private static final PathPattern WAGERS_PATTERN =
      PathPatternParser.defaultInstance.parse("/v1/internal/wallets/*/wagers");
  private static final PathPattern PAYOUTS_PATTERN =
      PathPatternParser.defaultInstance.parse("/v1/internal/wallets/*/payouts");
  private static final PathPattern REFUNDS_PATTERN =
      PathPatternParser.defaultInstance.parse("/v1/internal/wallets/*/refunds");
  private static final PathPattern LEDGER_ENTRIES_PATTERN =
      PathPatternParser.defaultInstance.parse("/v1/internal/wallets/*/ledger-entries");

  private final InternalSecurityProperties properties;
  private final FixedWindowCounter wagerCounters;
  private final FixedWindowCounter payoutCounters;
  private final FixedWindowCounter refundCounters;
  private final FixedWindowCounter lookupCounters;
  private final Semaphore bulkheadSemaphore;
  private final Map<String, Semaphore> clientBulkheads = new ConcurrentHashMap<>();
  private final int perClientPermits;

  public InternalRateLimitFilter(
      InternalSecurityProperties properties,
      Clock clock,
      @org.springframework.beans.factory.annotation.Value(
              "${spring.datasource.hikari.maximum-pool-size:10}")
          int maxPoolSize) {
    this.properties = properties;
    this.wagerCounters = new FixedWindowCounter(clock, 60);
    this.payoutCounters = new FixedWindowCounter(clock, 60);
    this.refundCounters = new FixedWindowCounter(clock, 60);
    this.lookupCounters = new FixedWindowCounter(clock, 60);

    // Bulkhead: 60% of HikariCP max pool size
    int permits = (int) Math.max(1, maxPoolSize * properties.bulkheadMaxPoolRatio());
    this.bulkheadSemaphore = new Semaphore(permits, true);
    this.perClientPermits = Math.max(1, permits - 1);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {

    // Only apply to internal endpoints with authenticated service principal
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth == null
        || auth.getPrincipal() == null
        || !(auth.getPrincipal() instanceof AuthenticatedService)) {
      filterChain.doFilter(request, response);
      return;
    }

    AuthenticatedService principal = (AuthenticatedService) auth.getPrincipal();
    String serviceId = principal.serviceId();

    // Determine endpoint type and rate limit
    EndpointType endpointType = resolveEndpointType(request);
    if (endpointType == null) {
      filterChain.doFilter(request, response);
      return;
    }

    // Per-client bulkhead reserves capacity for every other game service, then global cap.
    Semaphore clientBulkhead =
        clientBulkheads.computeIfAbsent(serviceId, id -> new Semaphore(perClientPermits, true));
    if (!clientBulkhead.tryAcquire()) {
      writeServiceUnavailable(
          response, "Internal service client bulkhead saturated. Please retry shortly.");
      return;
    }
    if (!bulkheadSemaphore.tryAcquire()) {
      clientBulkhead.release();
      writeServiceUnavailable(
          response, "Internal service bulkhead saturated. Please retry shortly.");
      return;
    }

    try {
      // Apply rate limiting
      RateLimitDecision decision = applyRateLimit(serviceId, endpointType, response);
      if (decision.exceeded()) {
        return; // Response already written
      }

      // Store decision for response headers (already set in applyRateLimit)
      filterChain.doFilter(request, response);
    } finally {
      bulkheadSemaphore.release();
      clientBulkhead.release();
    }
  }

  private @Nullable EndpointType resolveEndpointType(HttpServletRequest request) {
    PathContainer path;
    try {
      path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
    } catch (IllegalArgumentException ex) {
      return null;
    }

    if (HttpMethod.POST.matches(request.getMethod()) && WAGERS_PATTERN.matches(path)) {
      return EndpointType.WAGER;
    }
    if (HttpMethod.POST.matches(request.getMethod()) && PAYOUTS_PATTERN.matches(path)) {
      return EndpointType.PAYOUT;
    }
    if (HttpMethod.POST.matches(request.getMethod()) && REFUNDS_PATTERN.matches(path)) {
      return EndpointType.REFUND;
    }
    if (HttpMethod.GET.matches(request.getMethod()) && LEDGER_ENTRIES_PATTERN.matches(path)) {
      return EndpointType.LOOKUP;
    }
    return null;
  }

  private RateLimitDecision applyRateLimit(
      String serviceId, EndpointType type, HttpServletResponse response) throws IOException {

    FixedWindowCounter counters =
        switch (type) {
          case WAGER -> wagerCounters;
          case PAYOUT -> payoutCounters;
          case REFUND -> refundCounters;
          case LOOKUP -> lookupCounters;
        };

    int limit = limitFor(serviceId, type);

    String bucketKey = serviceId + ":" + type.name();

    try {
      FixedWindowCounter.Hit hit = counters.hit(bucketKey);
      int currentCount = hit.count();
      long resetSeconds = hit.resetSeconds();
      int remaining = Math.max(0, limit - currentCount);

      response.setHeader(HEADER_LIMIT, String.valueOf(limit));
      response.setHeader(HEADER_REMAINING, String.valueOf(remaining));
      response.setHeader(HEADER_RESET, String.valueOf(resetSeconds));

      if (currentCount > limit) {
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(resetSeconds));
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response
            .getWriter()
            .write(
                "{\"type\":\"https://casino.gnovoab.com/errors/rate-limit-exceeded\","
                    + "\"title\":\"Too Many Requests\","
                    + "\"status\":429,"
                    + "\"detail\":\"Rate limit exceeded. Please retry later.\","
                    + "\"errorCode\":\"RATE_LIMIT_EXCEEDED\"}");
        return new RateLimitDecision(true, limit, remaining, resetSeconds);
      }

      return new RateLimitDecision(false, limit, remaining, resetSeconds);
    } catch (RuntimeException ex) {
      LOG.warn("Internal rate-limit counter failed: {}", ex.getClass().getName());
      writeServiceUnavailable(response, "Service temporarily unavailable. Please retry shortly.");
      return new RateLimitDecision(true, 0, 0, 0);
    }
  }

  private int limitFor(String serviceId, EndpointType type) {
    InternalSecurityProperties.ClientConfig client =
        properties.clients() == null ? null : properties.clients().get(serviceId);
    if (client != null && client.enabled()) {
      Integer configured =
          switch (type) {
            case WAGER -> client.wagerRateLimitPerMinute();
            case PAYOUT -> client.payoutRateLimitPerMinute();
            case REFUND -> client.refundRateLimitPerMinute();
            case LOOKUP -> client.lookupRateLimitPerMinute();
          };
      if (configured != null) {
        return configured;
      }
    }
    return switch (type) {
      case WAGER -> properties.wagerRateLimitPerMinute();
      case PAYOUT -> properties.payoutRateLimitPerMinute();
      case REFUND -> properties.refundRateLimitPerMinute();
      case LOOKUP -> properties.lookupRateLimitPerMinute();
    };
  }

  private static void writeServiceUnavailable(HttpServletResponse response, String detail)
      throws IOException {
    response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    response
        .getWriter()
        .write(
            "{\"type\":\"https://casino.gnovoab.com/errors/service-unavailable\","
                + "\"title\":\"Service Unavailable\","
                + "\"status\":503,"
                + "\"detail\":\""
                + detail
                + "\","
                + "\"errorCode\":\"SERVICE_UNAVAILABLE\"}");
  }

  private enum EndpointType {
    WAGER,
    PAYOUT,
    REFUND,
    LOOKUP
  }

  private record RateLimitDecision(boolean exceeded, int limit, int remaining, long resetSeconds) {}
}
