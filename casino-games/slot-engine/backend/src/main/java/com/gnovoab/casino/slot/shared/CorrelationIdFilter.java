package com.gnovoab.casino.slot.shared;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Propagates the strictly validated {@code X-Correlation-Id} (or a silent UUID fallback) into the
 * MDC and response headers. Wired by {@code SecurityConfig}, never auto-registered as a bean.
 */
public final class CorrelationIdFilter extends OncePerRequestFilter {

  public static final String HEADER_NAME = "X-Correlation-Id";
  public static final String MDC_KEY = "correlationId";

  private static final Logger LOG = LoggerFactory.getLogger(CorrelationIdFilter.class);
  private static final Pattern VALID_CORRELATION_ID = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");

  private static final String SERVICE_UNAVAILABLE_PROBLEM_JSON =
      "{\"type\":\"https://slot-engine.gnovoab.com/errors/service-unavailable\","
          + "\"title\":\"Service Unavailable\","
          + "\"status\":503,"
          + "\"detail\":\"Service temporarily unavailable. Please retry shortly.\","
          + "\"errorCode\":\"SERVICE_UNAVAILABLE\"}";

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    try {
      String incoming = request.getHeader(HEADER_NAME);
      String correlationId =
          incoming != null && VALID_CORRELATION_ID.matcher(incoming).matches()
              ? incoming
              : UUID.randomUUID().toString();
      MDC.put(MDC_KEY, correlationId);
      response.setHeader(HEADER_NAME, correlationId);
    } catch (RuntimeException ex) {
      LOG.warn("Correlation ID resolution failed: {}", ex.getClass().getName());
      MDC.remove(MDC_KEY);
      response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
      response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
      response.getWriter().write(SERVICE_UNAVAILABLE_PROBLEM_JSON);
      return;
    }
    try {
      filterChain.doFilter(request, response);
    } finally {
      MDC.remove(MDC_KEY);
    }
  }
}
