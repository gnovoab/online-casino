package com.gnovoab.virtualsports.football.sportsbook.web;

import com.gnovoab.virtualsports.football.sportsbook.shared.ProblemWriter;
import com.gnovoab.virtualsports.football.sportsbook.shared.TraceHeaderValidator;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import tools.jackson.databind.json.JsonMapper;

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

  private final JsonMapper jsonMapper;
  private final String problemTypeBaseUri;

  public CorrelationIdFilter(JsonMapper jsonMapper, String problemTypeBaseUri) {
    this.jsonMapper = jsonMapper;
    this.problemTypeBaseUri = problemTypeBaseUri;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String correlationId =
        TraceHeaderValidator.validCorrelationId(request.getHeader(CORRELATION_HEADER));
    if (correlationId == null) {
      correlationId = UUID.randomUUID().toString();
    }
    request.setAttribute(CORRELATION_ATTRIBUTE, correlationId);
    response.setHeader(CORRELATION_HEADER, correlationId);
    String path;
    try {
      path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication().value();
    } catch (IllegalArgumentException ex) {
      ProblemWriter.write(
          response,
          jsonMapper,
          problemTypeBaseUri,
          HttpStatus.BAD_REQUEST,
          "Validation Error",
          "Request path is invalid.",
          "VALIDATION_ERROR");
      return;
    }
    if (path.startsWith("/v1/")) {
      response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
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
