package com.gnovoab.virtualsports.football.engine.config;

import com.gnovoab.virtualsports.football.engine.shared.SnapshotPaths;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Validates or generates {@code X-Correlation-Id}, echoes it on the response, sets {@code
 * Cache-Control: no-store} for Snapshot routes, and exposes the id to structured logs via MDC.
 * Constructed in configuration (never annotated {@code @Component}).
 */
public final class CorrelationIdFilter extends OncePerRequestFilter {

  public static final String HEADER = "X-Correlation-Id";
  public static final String REQUEST_ATTRIBUTE = CorrelationIdFilter.class.getName() + ".value";
  public static final String MDC_KEY = "correlationId";

  private static final Pattern VALID_CORRELATION_ID = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String correlationId = resolve(request.getHeader(HEADER));
    request.setAttribute(REQUEST_ATTRIBUTE, correlationId);
    response.setHeader(HEADER, correlationId);
    if (SnapshotPaths.matches(request)) {
      response.setHeader("Cache-Control", "no-store");
    }
    MDC.put(MDC_KEY, correlationId);
    try {
      filterChain.doFilter(request, response);
    } finally {
      MDC.remove(MDC_KEY);
    }
  }

  public static String resolve(String candidate) {
    if (candidate != null && VALID_CORRELATION_ID.matcher(candidate).matches()) {
      return candidate;
    }
    return UUID.randomUUID().toString();
  }
}
