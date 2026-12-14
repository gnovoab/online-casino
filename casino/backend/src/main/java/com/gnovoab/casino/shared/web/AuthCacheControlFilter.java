package com.gnovoab.casino.shared.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Emits {@code Cache-Control: no-store} on all {@code /v1/auth/*} responses (including 429, 403,
 * 401, and 5xx error responses) per ADR-005.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class AuthCacheControlFilter extends OncePerRequestFilter {

  public static final String CACHE_CONTROL_NO_STORE = "no-store";
  private static final String AUTH_PATH_PREFIX = "/v1/auth/";

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String uri = request.getRequestURI();
    if (uri != null && (uri.startsWith(AUTH_PATH_PREFIX) || "/v1/auth".equals(uri))) {
      response.setHeader(HttpHeaders.CACHE_CONTROL, CACHE_CONTROL_NO_STORE);
    }
    filterChain.doFilter(request, response);
  }
}
