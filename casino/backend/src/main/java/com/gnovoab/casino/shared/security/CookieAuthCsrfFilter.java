package com.gnovoab.casino.shared.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Enforces ADR-005 CSRF checks on cookie-authenticated endpoints ({@code POST /v1/auth/refresh} and
 * {@code POST /v1/auth/logout}) in strict order after per-IP rate limiting:
 *
 * <ol>
 *   <li>Exact {@code Origin} allowlist match (no {@code Referer} fallback; rejects missing, blank,
 *       {@code null}, wildcard, or duplicate {@code Origin} headers with {@code 403}).
 *   <li>Exact {@code X-Casino-Client: web} custom header (rejects missing, invalid, or duplicate
 *       values with {@code 403}).
 * </ol>
 *
 * <p>Never emits {@code Set-Cookie} ({@code ClearCookie}) and never echoes rejected header values
 * in the response body. Always emits {@code Vary: Origin} on short-circuit {@code 403} responses,
 * and writes CORS response headers only when the incoming {@code Origin} matched the allowlist.
 */
public class CookieAuthCsrfFilter extends OncePerRequestFilter {

  public static final String CLIENT_HEADER_NAME = "X-Casino-Client";
  public static final String EXPECTED_CLIENT_VALUE = "web";

  private static final Logger LOG = LoggerFactory.getLogger(CookieAuthCsrfFilter.class);

  private static final String SERVICE_UNAVAILABLE_PROBLEM_JSON =
      "{\"type\":\"https://casino.gnovoab.com/errors/service-unavailable\","
          + "\"title\":\"Service Unavailable\","
          + "\"status\":503,"
          + "\"detail\":\"Service temporarily unavailable. Please retry shortly.\","
          + "\"errorCode\":\"SERVICE_UNAVAILABLE\"}";

  private static final PathPattern REFRESH_PATTERN =
      PathPatternParser.defaultInstance.parse("/v1/auth/refresh");
  private static final PathPattern LOGOUT_PATTERN =
      PathPatternParser.defaultInstance.parse("/v1/auth/logout");

  private final Set<String> allowedOrigins;

  public CookieAuthCsrfFilter(CorsProperties corsProperties) {
    this.allowedOrigins = Set.copyOf(corsProperties.effectiveAllowedOrigins());
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    boolean protectedRoute;
    try {
      protectedRoute = requiresCsrfCheck(request);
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

    if (!protectedRoute) {
      filterChain.doFilter(request, response);
      return;
    }

    try {
      if (!hasAllowedExactOrigin(request)) {
        response.addHeader(HttpHeaders.VARY, HttpHeaders.ORIGIN);
        writeForbidden(
            response,
            "CSRF_ORIGIN_REJECTED",
            "Origin Rejected",
            "Request origin is missing or not allowed.");
        return;
      }

      if (!hasValidClientHeader(request)) {
        SecurityConfig.applyShortCircuitCorsHeaders(request, response, allowedOrigins);
        writeForbidden(
            response,
            "INVALID_CLIENT_HEADER",
            "Invalid Client Header",
            "Missing or invalid X-Casino-Client header.");
        return;
      }
    } catch (RuntimeException ex) {
      LOG.warn("Cookie-auth CSRF validation failed: {}", ex.getClass().getName());
      // Mirror the INVALID_CLIENT_HEADER short-circuit: browsers need CORS headers to surface
      // the 503 body. Guarded because the helper re-reads Origin and may be the thrower.
      try {
        SecurityConfig.applyShortCircuitCorsHeaders(request, response, allowedOrigins);
      } catch (RuntimeException ignored) {
        // Best-effort CORS only; the 503 response below is written regardless.
      }
      response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
      response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
      response.getWriter().write(SERVICE_UNAVAILABLE_PROBLEM_JSON);
      return;
    }

    filterChain.doFilter(request, response);
  }

  private static boolean requiresCsrfCheck(HttpServletRequest request) {
    if (!HttpMethod.POST.matches(request.getMethod())) {
      return false;
    }
    PathContainer path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
    return REFRESH_PATTERN.matches(path) || LOGOUT_PATTERN.matches(path);
  }

  private boolean hasAllowedExactOrigin(HttpServletRequest request) {
    String origin = singleHeaderValue(request, HttpHeaders.ORIGIN);
    if (origin == null || origin.isBlank()) {
      return false;
    }
    if ("null".equalsIgnoreCase(origin) || "*".equals(origin) || origin.contains("*")) {
      return false;
    }
    return allowedOrigins.contains(origin);
  }

  private static boolean hasValidClientHeader(HttpServletRequest request) {
    String client = singleHeaderValue(request, CLIENT_HEADER_NAME);
    return EXPECTED_CLIENT_VALUE.equals(client);
  }

  static @Nullable String singleHeaderValue(HttpServletRequest request, String headerName) {
    Enumeration<String> headers = request.getHeaders(headerName);
    if (headers == null || !headers.hasMoreElements()) {
      return null;
    }
    String first = headers.nextElement();
    if (headers.hasMoreElements()) {
      return null;
    }
    return first;
  }

  private static void writeForbidden(
      HttpServletResponse response, String errorCode, String title, String detail)
      throws IOException {
    response.setStatus(HttpStatus.FORBIDDEN.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    String typeSuffix = errorCode.toLowerCase(Locale.ROOT).replace('_', '-');
    response
        .getWriter()
        .write(
            "{\"type\":\"https://casino.gnovoab.com/errors/"
                + typeSuffix
                + "\",\"title\":\""
                + title
                + "\",\"status\":403,\"detail\":\""
                + detail
                + "\",\"errorCode\":\""
                + errorCode
                + "\"}");
  }
}
