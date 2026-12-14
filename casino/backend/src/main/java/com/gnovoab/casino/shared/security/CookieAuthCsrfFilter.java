package com.gnovoab.casino.shared.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Enumeration;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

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
 * in the response body.
 */
public class CookieAuthCsrfFilter extends OncePerRequestFilter {

  public static final String CLIENT_HEADER_NAME = "X-Casino-Client";
  public static final String EXPECTED_CLIENT_VALUE = "web";

  private static final Set<String> PROTECTED_PATHS = Set.of("/v1/auth/refresh", "/v1/auth/logout");

  private final Set<String> allowedOrigins;

  public CookieAuthCsrfFilter(CorsProperties corsProperties) {
    this.allowedOrigins = Set.copyOf(corsProperties.effectiveAllowedOrigins());
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    if (!requiresCsrfCheck(request)) {
      filterChain.doFilter(request, response);
      return;
    }

    if (!hasAllowedExactOrigin(request)) {
      writeForbidden(
          response,
          "CSRF_ORIGIN_REJECTED",
          "Origin Rejected",
          "Request origin is missing or not allowed.");
      return;
    }

    if (!hasValidClientHeader(request)) {
      writeForbidden(
          response,
          "INVALID_CLIENT_HEADER",
          "Invalid Client Header",
          "Missing or invalid X-Casino-Client header.");
      return;
    }

    filterChain.doFilter(request, response);
  }

  private static boolean requiresCsrfCheck(HttpServletRequest request) {
    return HttpMethod.POST.matches(request.getMethod())
        && PROTECTED_PATHS.contains(request.getRequestURI());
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

  private static @org.jspecify.annotations.Nullable String singleHeaderValue(
      HttpServletRequest request, String headerName) {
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
    String typeSuffix = errorCode.toLowerCase(java.util.Locale.ROOT).replace('_', '-');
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
