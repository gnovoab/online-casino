package com.gnovoab.casino.shared.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RateLimitFilter extends OncePerRequestFilter {

  public static final String HEADER_LIMIT = "RateLimit-Limit";
  public static final String HEADER_REMAINING = "RateLimit-Remaining";
  public static final String HEADER_RESET = "RateLimit-Reset";

  private final RateLimitProperties properties;
  private final Clock clock;
  private final ConcurrentHashMap<String, WindowCounter> counters = new ConcurrentHashMap<>();
  private final AtomicLong lastCleanupWindow = new AtomicLong(Long.MIN_VALUE);

  public RateLimitFilter(RateLimitProperties properties, Clock clock) {
    this.properties = properties;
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
    int limit = resolveLimit(request);
    if (!properties.enabled() || limit <= 0) {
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
    String bucketKey = request.getRequestURI() + ":" + clientIp;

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
    int remaining = Math.max(0, limit - currentCount);

    response.setHeader(HEADER_LIMIT, String.valueOf(limit));
    response.setHeader(HEADER_REMAINING, String.valueOf(remaining));
    response.setHeader(HEADER_RESET, String.valueOf(resetSeconds));

    if (currentCount > limit) {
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

  private int resolveLimit(HttpServletRequest request) {
    if (!HttpMethod.POST.matches(request.getMethod())) {
      return 0;
    }
    String uri = request.getRequestURI();
    if ("/v1/auth/login".equals(uri)) {
      return properties.loginPerMinute();
    }
    if ("/v1/auth/register".equals(uri)) {
      return properties.registerPerMinute();
    }
    if ("/v1/auth/refresh".equals(uri)) {
      return properties.refreshPerMinute();
    }
    if ("/v1/auth/logout".equals(uri)) {
      return properties.logoutPerMinute();
    }
    return 0;
  }

  private void evictExpiredWindowsIfRolledOver(long currentWindowStart) {
    long previous = lastCleanupWindow.get();
    if (currentWindowStart > previous
        && lastCleanupWindow.compareAndSet(previous, currentWindowStart)) {
      counters.entrySet().removeIf(entry -> entry.getValue().windowStart() < currentWindowStart);
    }
  }

  private record WindowCounter(long windowStart, int count) {}
}
