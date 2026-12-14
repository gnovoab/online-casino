package com.gnovoab.casino.shared.web;

import com.gnovoab.casino.shared.security.CorsProperties;
import com.gnovoab.casino.shared.security.SecurityConfig;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RateLimitFilter extends OncePerRequestFilter {

  public static final String HEADER_LIMIT = "RateLimit-Limit";
  public static final String HEADER_REMAINING = "RateLimit-Remaining";
  public static final String HEADER_RESET = "RateLimit-Reset";

  private static final String CANONICAL_LOGIN = "/v1/auth/login";
  private static final String CANONICAL_REGISTER = "/v1/auth/register";
  private static final String CANONICAL_REFRESH = "/v1/auth/refresh";
  private static final String CANONICAL_LOGOUT = "/v1/auth/logout";

  private static final PathPattern LOGIN_PATTERN =
      PathPatternParser.defaultInstance.parse(CANONICAL_LOGIN);
  private static final PathPattern REGISTER_PATTERN =
      PathPatternParser.defaultInstance.parse(CANONICAL_REGISTER);
  private static final PathPattern REFRESH_PATTERN =
      PathPatternParser.defaultInstance.parse(CANONICAL_REFRESH);
  private static final PathPattern LOGOUT_PATTERN =
      PathPatternParser.defaultInstance.parse(CANONICAL_LOGOUT);

  private final RateLimitProperties properties;
  private final Set<String> allowedOrigins;
  private final Clock clock;
  private final ConcurrentHashMap<String, WindowCounter> counters = new ConcurrentHashMap<>();
  private final AtomicLong lastCleanupWindow = new AtomicLong(Long.MIN_VALUE);

  public RateLimitFilter(
      RateLimitProperties properties, CorsProperties corsProperties, Clock clock) {
    this.properties = properties;
    this.allowedOrigins = Set.copyOf(corsProperties.effectiveAllowedOrigins());
    this.clock = clock;
  }

  public void reset() {
    counters.clear();
    lastCleanupWindow.set(Long.MIN_VALUE);
  }

  int trackedBucketCount() {
    return counters.size();
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    RouteLimit routeLimit;
    try {
      routeLimit = resolveRouteLimit(request);
    } catch (IllegalArgumentException ex) {
      response.setStatus(HttpStatus.BAD_REQUEST.value());
      response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
      response
          .getWriter()
          .write(
              "{\"type\":\"https://casino.gnovoab.com/errors/malformed-request-path\","
                  + "\"title\":\"Bad Request\","
                  + "\"status\":400,"
                  + "\"detail\":\"Request path contains malformed percent-encoding.\","
                  + "\"errorCode\":\"MALFORMED_REQUEST_PATH\"}");
      return;
    }

    if (!properties.enabled() || routeLimit == null || routeLimit.limit() <= 0) {
      filterChain.doFilter(request, response);
      return;
    }

    long windowSeconds = properties.windowSeconds();
    long nowEpochSec = clock.instant().getEpochSecond();
    long windowStart = (nowEpochSec / windowSeconds) * windowSeconds;
    long resetSeconds = Math.max(1L, (windowStart + windowSeconds) - nowEpochSec);

    evictExpiredWindowsIfRolledOver(windowStart);

    // Proxy headers are resolved by Tomcat RemoteIp (trusted internal proxies only); never trust
    // X-Forwarded-For directly, or clients can mint a new rate-limit bucket per request.
    String clientIp = request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown";
    String bucketKey = routeLimit.canonicalRoute() + ":" + clientIp;

    WindowCounter counter =
        counters.compute(
            bucketKey,
            (k, existing) -> {
              if (existing == null || existing.windowStart() != windowStart) {
                return new WindowCounter(windowStart, 1);
              }
              return new WindowCounter(windowStart, existing.count() + 1);
            });

    int currentCount = counter.count();
    int limit = routeLimit.limit();
    int remaining = Math.max(0, limit - currentCount);

    response.setHeader(HEADER_LIMIT, String.valueOf(limit));
    response.setHeader(HEADER_REMAINING, String.valueOf(remaining));
    response.setHeader(HEADER_RESET, String.valueOf(resetSeconds));

    if (currentCount > limit) {
      SecurityConfig.applyShortCircuitCorsHeaders(request, response, allowedOrigins);
      response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
      response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(resetSeconds));
      response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
      String body =
          "{\"type\":\"https://casino.gnovoab.com/errors/rate-limit-exceeded\","
              + "\"title\":\"Too Many Requests\","
              + "\"status\":429,"
              + "\"detail\":\"Rate limit exceeded. Please retry later.\","
              + "\"errorCode\":\"RATE_LIMIT_EXCEEDED\"}";
      response.getWriter().write(body);
      return;
    }

    filterChain.doFilter(request, response);
  }

  private @Nullable RouteLimit resolveRouteLimit(HttpServletRequest request) {
    if (!HttpMethod.POST.matches(request.getMethod())) {
      return null;
    }
    PathContainer path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
    if (LOGIN_PATTERN.matches(path)) {
      return new RouteLimit(CANONICAL_LOGIN, properties.loginPerMinute());
    }
    if (REGISTER_PATTERN.matches(path)) {
      return new RouteLimit(CANONICAL_REGISTER, properties.registerPerMinute());
    }
    if (REFRESH_PATTERN.matches(path)) {
      return new RouteLimit(CANONICAL_REFRESH, properties.refreshPerMinute());
    }
    if (LOGOUT_PATTERN.matches(path)) {
      return new RouteLimit(CANONICAL_LOGOUT, properties.logoutPerMinute());
    }
    return null;
  }

  private void evictExpiredWindowsIfRolledOver(long currentWindowStart) {
    long previous = lastCleanupWindow.get();
    if (currentWindowStart > previous
        && lastCleanupWindow.compareAndSet(previous, currentWindowStart)) {
      counters.entrySet().removeIf(entry -> entry.getValue().windowStart() < currentWindowStart);
    }
  }

  private record RouteLimit(String canonicalRoute, int limit) {}

  private record WindowCounter(long windowStart, int count) {}
}
