package com.gnovoab.casino.shared.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * JWT authentication filter for player-facing routes (Chain 2). NOT annotated with @Component —
 * instantiated directly in SecurityConfig to satisfy ArchUnit rule forbidding @Component/@Service
 * on Filters in {@code ..shared.security..}.
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {

  private static final String BEARER_PREFIX = "Bearer ";
  private static final String SELF_EXCLUDED_PROBLEM_JSON =
      "{\"type\":\"https://casino.gnovoab.com/errors/self-excluded\","
          + "\"title\":\"Self-Excluded\","
          + "\"status\":403,"
          + "\"detail\":\"Account is blocked due to active self-exclusion.\","
          + "\"errorCode\":\"SELF_EXCLUDED\"}";

  // Branch-accurate details (Tier-2 H2): the account-status detail is reserved for the
  // PlayerAccessStatusPort lookup branch; token-verification and cookie-clearing failures use the
  // generic detail shared with the other auth filters' 503 containment responses.
  private static final String STATUS_UNAVAILABLE_PROBLEM_JSON =
      "{\"type\":\"https://casino.gnovoab.com/errors/service-unavailable\","
          + "\"title\":\"Service Unavailable\","
          + "\"status\":503,"
          + "\"detail\":\"Account status could not be verified. Please retry shortly.\","
          + "\"errorCode\":\"SERVICE_UNAVAILABLE\"}";

  private static final String GENERIC_SERVICE_UNAVAILABLE_PROBLEM_JSON =
      "{\"type\":\"https://casino.gnovoab.com/errors/service-unavailable\","
          + "\"title\":\"Service Unavailable\","
          + "\"status\":503,"
          + "\"detail\":\"Service temporarily unavailable. Please retry shortly.\","
          + "\"errorCode\":\"SERVICE_UNAVAILABLE\"}";

  private static final Logger LOG = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

  private static final List<PathPattern> PUBLIC_POST_PATTERNS =
      List.of(
          PathPatternParser.defaultInstance.parse("/v1/auth/register"),
          PathPatternParser.defaultInstance.parse("/v1/auth/login"),
          PathPatternParser.defaultInstance.parse("/v1/auth/refresh"),
          PathPatternParser.defaultInstance.parse("/v1/auth/logout"));
  private static final PathPattern LOBBY_GAMES_PATTERN =
      PathPatternParser.defaultInstance.parse("/v1/lobby/games");
  private static final List<PathPattern> HEALTH_PATTERNS =
      List.of(
          PathPatternParser.defaultInstance.parse("/actuator/health"),
          PathPatternParser.defaultInstance.parse("/actuator/health/**"));
  private static final PathPattern JWKS_PATTERN =
      PathPatternParser.defaultInstance.parse("/.well-known/jwks.json");

  private final JwtService jwtService;
  private final PlayerAccessStatusPort playerAccessStatusPort;
  private final RefreshCookieSupport refreshCookieSupport;

  public JwtAuthenticationFilter(
      JwtService jwtService,
      PlayerAccessStatusPort playerAccessStatusPort,
      RefreshCookieSupport refreshCookieSupport) {
    this.jwtService = jwtService;
    this.playerAccessStatusPort = playerAccessStatusPort;
    this.refreshCookieSupport = refreshCookieSupport;
  }

  /**
   * Skips permitAll and cookie-authenticated routes so a stale Bearer JWT cannot short-circuit them
   * (refresh/logout/login/register, lobby games, health, JWKS).
   */
  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    PathContainer path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
    if (HEALTH_PATTERNS.stream().anyMatch(p -> p.matches(path))) {
      return true;
    }
    if (HttpMethod.GET.matches(request.getMethod()) && LOBBY_GAMES_PATTERN.matches(path)) {
      return true;
    }
    if (HttpMethod.GET.matches(request.getMethod()) && JWKS_PATTERN.matches(path)) {
      return true;
    }
    return HttpMethod.POST.matches(request.getMethod())
        && PUBLIC_POST_PATTERNS.stream().anyMatch(p -> p.matches(path));
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
    LOG.debug(
        "JwtAuthenticationFilter: processing request {} {} with auth header: {}",
        request.getMethod(),
        request.getRequestURI(),
        authHeader != null ? "present" : "null");
    if (authHeader != null && authHeader.startsWith(BEARER_PREFIX)) {
      String token = authHeader.substring(BEARER_PREFIX.length()).trim();
      Optional<AuthenticatedPlayer> verified;
      try {
        verified = jwtService.verifyAccessToken(token);
      } catch (RuntimeException ex) {
        LOG.warn("Access token verification failed: {}", ex.getClass().getName());
        writeServiceUnavailable(response, GENERIC_SERVICE_UNAVAILABLE_PROBLEM_JSON);
        return;
      }
      if (verified.isPresent()) {
        AuthenticatedPlayer player = verified.get();
        PlayerAccessStatusPort.AccessStatus status;
        try {
          status = playerAccessStatusPort.lookupStatus(player.playerId());
        } catch (RuntimeException ex) {
          LOG.warn("Player access status lookup failed: {}", ex.getClass().getName());
          writeServiceUnavailable(response);
          return;
        }
        if (status == PlayerAccessStatusPort.AccessStatus.SELF_EXCLUDED) {
          String clearCookie;
          try {
            clearCookie = refreshCookieSupport.clearRefreshCookie().toString();
          } catch (RuntimeException ex) {
            LOG.warn("Refresh cookie clearing failed: {}", ex.getClass().getName());
            writeServiceUnavailable(response, GENERIC_SERVICE_UNAVAILABLE_PROBLEM_JSON);
            return;
          }
          response.setStatus(HttpStatus.FORBIDDEN.value());
          response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
          response.addHeader(HttpHeaders.SET_COOKIE, clearCookie);
          response.getWriter().write(SELF_EXCLUDED_PROBLEM_JSON);
          return;
        }
        if (status == PlayerAccessStatusPort.AccessStatus.ACTIVE) {
          var authentication =
              new UsernamePasswordAuthenticationToken(
                  player, null, List.of(new SimpleGrantedAuthority("ROLE_PLAYER")));
          SecurityContextHolder.getContext().setAuthentication(authentication);
        }
      }
    }
    filterChain.doFilter(request, response);
  }

  private static void writeServiceUnavailable(HttpServletResponse response) throws IOException {
    writeServiceUnavailable(response, STATUS_UNAVAILABLE_PROBLEM_JSON);
  }

  private static void writeServiceUnavailable(HttpServletResponse response, String problemJson)
      throws IOException {
    response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.getWriter().write(problemJson);
  }
}
