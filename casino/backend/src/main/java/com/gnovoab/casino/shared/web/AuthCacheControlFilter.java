package com.gnovoab.casino.shared.web;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Emits {@code Cache-Control: no-store} on all {@code /v1/auth/*} responses (including 429, 403,
 * 401, 400, 405, 5xx, and error dispatches) per ADR-005.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class AuthCacheControlFilter extends OncePerRequestFilter {

  public static final String CACHE_CONTROL_NO_STORE = "no-store";

  private static final PathPattern AUTH_WILDCARD_PATTERN =
      PathPatternParser.defaultInstance.parse("/v1/auth/**");
  private static final PathPattern AUTH_ROOT_PATTERN =
      PathPatternParser.defaultInstance.parse("/v1/auth");

  @Override
  protected boolean shouldNotFilterErrorDispatch() {
    return false;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    PathContainer path;
    try {
      path = resolvePath(request);
    } catch (IllegalArgumentException ex) {
      response.setHeader(HttpHeaders.CACHE_CONTROL, CACHE_CONTROL_NO_STORE);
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

    if (path != null && (AUTH_WILDCARD_PATTERN.matches(path) || AUTH_ROOT_PATTERN.matches(path))) {
      response.setHeader(HttpHeaders.CACHE_CONTROL, CACHE_CONTROL_NO_STORE);
    }
    filterChain.doFilter(request, response);
  }

  private static @org.jspecify.annotations.Nullable PathContainer resolvePath(
      HttpServletRequest request) {
    if (request.getDispatcherType() == DispatcherType.ERROR) {
      Object errorUri = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
      if (errorUri instanceof String uriString && !uriString.isBlank()) {
        return PathContainer.parsePath(uriString, PathContainer.Options.HTTP_PATH);
      }
    }
    return ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
  }
}
