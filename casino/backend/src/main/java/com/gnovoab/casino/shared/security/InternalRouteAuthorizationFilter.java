package com.gnovoab.casino.shared.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Enforces optional per-client internal wallet operation allow-lists before any rate-limit,
 * body-cap, or database work. Clients without explicit allowed-operations keep legacy behavior. Not
 * annotated with @Component; instantiated directly in {@code SecurityConfig}.
 */
public class InternalRouteAuthorizationFilter extends OncePerRequestFilter {

  private static final PathPattern WAGERS =
      PathPatternParser.defaultInstance.parse("/v1/internal/wallets/*/wagers");
  private static final PathPattern PAYOUTS =
      PathPatternParser.defaultInstance.parse("/v1/internal/wallets/*/payouts");
  private static final PathPattern REFUNDS =
      PathPatternParser.defaultInstance.parse("/v1/internal/wallets/*/refunds");
  private static final PathPattern LEDGER_ENTRIES =
      PathPatternParser.defaultInstance.parse("/v1/internal/wallets/*/ledger-entries");

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication == null
        || !(authentication.getPrincipal() instanceof AuthenticatedService principal)) {
      filterChain.doFilter(request, response);
      return;
    }
    Set<String> allowedOperations = principal.allowedOperations();
    if (allowedOperations == null) {
      filterChain.doFilter(request, response);
      return;
    }
    String operation = operation(request);
    if (operation == null || !allowedOperations.contains(operation)) {
      writeForbidden(response);
      return;
    }
    filterChain.doFilter(request, response);
  }

  private static @Nullable String operation(HttpServletRequest request) {
    PathContainer path;
    try {
      path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
    } catch (IllegalArgumentException ex) {
      return null;
    }
    if (HttpMethod.POST.matches(request.getMethod())) {
      if (WAGERS.matches(path)) {
        return "wagers";
      }
      if (PAYOUTS.matches(path)) {
        return "payouts";
      }
      if (REFUNDS.matches(path)) {
        return "refunds";
      }
    } else if (HttpMethod.GET.matches(request.getMethod()) && LEDGER_ENTRIES.matches(path)) {
      return "ledger-entries";
    }
    return null;
  }

  private static void writeForbidden(HttpServletResponse response) throws IOException {
    response.setStatus(HttpStatus.FORBIDDEN.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    response
        .getWriter()
        .write(
            "{\"type\":\"https://casino.gnovoab.com/errors/forbidden\","
                + "\"title\":\"Forbidden\","
                + "\"status\":403,"
                + "\"detail\":\"Caller is not authorized for this internal wallet operation.\","
                + "\"errorCode\":\"FORBIDDEN\"}");
  }
}
