package com.gnovoab.virtualsports.football.sportsbook.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;

/**
 * Validates or generates X-Correlation-Id, echoes it on every response, sets no-store for /v1/**
 * responses and propagates trace ids into MDC. Constructed explicitly in SecurityConfig.
 */
public class CorrelationIdFilter extends OncePerRequestFilter {

  public static final String CORRELATION_HEADER = "X-Correlation-Id";
  public static final String CORRELATION_ATTRIBUTE = "football.correlationId";
  public static final String TRACEPARENT_HEADER = "traceparent";
  public static final String TRACESTATE_HEADER = "tracestate";
  public static final String TRACEPARENT_ATTRIBUTE = "football.traceParent";
  public static final String TRACESTATE_ATTRIBUTE = "football.traceState";
  private static final Pattern CORRELATION_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
  private static final Pattern TRACEPARENT_PATTERN =
      Pattern.compile("^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String incoming = request.getHeader(CORRELATION_HEADER);
    String correlationId =
        incoming != null && CORRELATION_PATTERN.matcher(incoming).matches()
            ? incoming
            : UUID.randomUUID().toString();
    request.setAttribute(CORRELATION_ATTRIBUTE, correlationId);
    response.setHeader(CORRELATION_HEADER, correlationId);
    String path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication().value();
    if (path.startsWith("/v1/")) {
      response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    }
    String traceParent = request.getHeader(TRACEPARENT_HEADER);
    if (traceParent != null && TRACEPARENT_PATTERN.matcher(traceParent).matches()) {
      request.setAttribute(TRACEPARENT_ATTRIBUTE, traceParent);
      String[] parts = traceParent.split("-");
      MDC.put("traceId", parts[1]);
      MDC.put("spanId", parts[2]);
    }
    String traceState = request.getHeader(TRACESTATE_HEADER);
    if (traceState != null && !traceState.isBlank() && traceState.length() <= 512) {
      request.setAttribute(TRACESTATE_ATTRIBUTE, traceState);
    }
    MDC.put("correlationId", correlationId);
    try {
      filterChain.doFilter(request, response);
    } finally {
      MDC.remove("traceId");
      MDC.remove("spanId");
      MDC.remove("correlationId");
    }
  }
}
