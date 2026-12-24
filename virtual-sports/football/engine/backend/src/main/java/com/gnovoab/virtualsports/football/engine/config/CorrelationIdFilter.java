package com.gnovoab.virtualsports.football.engine.config;

import com.gnovoab.virtualsports.football.engine.shared.SnapshotPaths;
import com.gnovoab.virtualsports.football.engine.shared.TraceHeaderValidator;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Validates or generates {@code X-Correlation-Id}, validates W3C {@code traceparent}/{@code
 * tracestate}, echoes the correlation id, sets {@code Cache-Control: no-store} for Snapshot routes,
 * and exposes validated trace ids to structured logs via MDC. Constructed in configuration (never
 * annotated {@code @Component}).
 */
public final class CorrelationIdFilter extends OncePerRequestFilter {

  public static final String HEADER = "X-Correlation-Id";
  public static final String TRACEPARENT_HEADER = "traceparent";
  public static final String TRACESTATE_HEADER = "tracestate";
  public static final String REQUEST_ATTRIBUTE = CorrelationIdFilter.class.getName() + ".value";
  public static final String TRACEPARENT_ATTRIBUTE = CorrelationIdFilter.class.getName() + ".trace";
  public static final String TRACESTATE_ATTRIBUTE =
      CorrelationIdFilter.class.getName() + ".traceState";
  public static final String MDC_KEY = "correlationId";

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
    String traceParent =
        TraceHeaderValidator.validTraceParent(request.getHeader(TRACEPARENT_HEADER));
    if (traceParent != null) {
      request.setAttribute(TRACEPARENT_ATTRIBUTE, traceParent);
      MDC.put("traceId", traceParent.substring(3, 35));
      MDC.put("spanId", traceParent.substring(36, 52));
    }
    String traceState = TraceHeaderValidator.validTraceState(request.getHeader(TRACESTATE_HEADER));
    if (traceState != null) {
      request.setAttribute(TRACESTATE_ATTRIBUTE, traceState);
    }
    MDC.put(MDC_KEY, correlationId);
    try {
      filterChain.doFilter(request, response);
    } finally {
      MDC.remove("traceId");
      MDC.remove("spanId");
      MDC.remove(MDC_KEY);
    }
  }

  public static String resolve(String candidate) {
    String valid = TraceHeaderValidator.validCorrelationId(candidate);
    return valid != null ? valid : UUID.randomUUID().toString();
  }
}
