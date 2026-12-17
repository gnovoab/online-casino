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
  public static final int JWKS_LIMIT_PER_MINUTE = 120;

  private static final String CANONICAL_LOGIN = "/v1/auth/login";
  private static final String CANONICAL_REGISTER = "/v1/auth/register";
  private static final String CANONICAL_REFRESH = "/v1/auth/refresh";
  private static final String CANONICAL_JWKS = "/.well-known/jwks.json";
  private static final Logger LOG = LoggerFactory.getLogger(RateLimitFilter.class);

  private static final String SERVICE_UNAVAILABLE_PROBLEM_JSON =
      "{\"type\":\"https://casino.gnovoab.com/errors/service-unavailable\","
          + "\"title\":\"Service Unavailable\","
          + "\"status\":503,"
          + "\"detail\":\"Service temporarily unavailable. Please retry shortly.\","
          + "\"errorCode\":\"SERVICE_UNAVAILABLE\"}";

  private static final String CANONICAL_LOGOUT = "/v1/auth/logout";

  private static final PathPattern LOGIN_PATTERN =
      PathPatternParser.defaultInstance.parse(CANONICAL_LOGIN);
  private static final PathPattern REGISTER_PATTERN =
      PathPatternParser.defaultInstance.parse(CANONICAL_REGISTER);
  private static final PathPattern REFRESH_PATTERN =
      PathPatternParser.defaultInstance.parse(CANONICAL_REFRESH);
  private static final PathPattern LOGOUT_PATTERN =
      PathPatternParser.defaultInstance.parse(CANONICAL_LOGOUT);
  private static final PathPattern JWKS_PATTERN =
      PathPatternParser.defaultInstance.parse(CANONICAL_JWKS);

  private final RateLimitProperties properties;
  private final Set<String> allowedOrigins;
  private final FixedWindowCounter counters;

  public RateLimitFilter(
      RateLimitProperties properties, CorsProperties corsProperties, Clock clock) {
    this.properties = properties;
    this.allowedOrigins = Set.copyOf(corsProperties.effectiveAllowedOrigins());
    this.counters = new FixedWindowCounter(clock, properties.windowSeconds());
  }

  /** Per-IP decision published on the request for downstream tighter-limit logic. */
  public record Decision(int limit, int remaining, long resetSeconds) {}

  public static final String DECISION_ATTRIBUTE = RateLimitFilter.class.getName() + ".DECISION";

  public void reset() {
    counters.reset();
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
      response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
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

    // Proxy headers are resolved by Tomcat RemoteIp (trusted internal proxies only); never trust
    // X-Forwarded-For directly, or clients can mint a new rate-limit bucket per request.
    String clientIp = request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown";
    String bucketKey = routeLimit.canonicalRoute() + ":" + clientIp;

    try {
      FixedWindowCounter.Hit hit = counters.hit(bucketKey);
      int currentCount = hit.count();
      long resetSeconds = hit.resetSeconds();
      int limit = routeLimit.limit();
      int remaining = Math.max(0, limit - currentCount);
      request.setAttribute(DECISION_ATTRIBUTE, new Decision(limit, remaining, resetSeconds));

      response.setHeader(HEADER_LIMIT, String.valueOf(limit));
      response.setHeader(HEADER_REMAINING, String.valueOf(remaining));
      response.setHeader(HEADER_RESET, String.valueOf(resetSeconds));

      if (currentCount > limit) {
        SecurityConfig.applyShortCircuitCorsHeaders(request, response, allowedOrigins);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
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
    } catch (RuntimeException ex) {
      LOG.warn("Rate-limit counter failed: {}", ex.getClass().getName());
      // Mirror the 429 short-circuit: browsers need CORS headers to surface the 503 body.
      // Guarded because the helper re-reads Origin and may itself fail; Vary is added first.
      try {
        SecurityConfig.applyShortCircuitCorsHeaders(request, response, allowedOrigins);
      } catch (RuntimeException ignored) {
        // Best-effort CORS only; the 503 response below is written regardless.
      }
      response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
      response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
      response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
      response.getWriter().write(SERVICE_UNAVAILABLE_PROBLEM_JSON);
      return;
    }

    filterChain.doFilter(request, response);
  }

  private @Nullable RouteLimit resolveRouteLimit(HttpServletRequest request) {
    PathContainer path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
    if (HttpMethod.GET.matches(request.getMethod()) && JWKS_PATTERN.matches(path)) {
      return new RouteLimit(CANONICAL_JWKS, JWKS_LIMIT_PER_MINUTE);
    }
    if (!HttpMethod.POST.matches(request.getMethod())) {
      return null;
    }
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

  private record RouteLimit(String canonicalRoute, int limit) {}
}
