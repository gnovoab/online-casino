package com.gnovoab.virtualsports.football.sportsbook.web;

import com.gnovoab.virtualsports.football.sportsbook.auth.AuthenticatedPlayer;
import com.gnovoab.virtualsports.football.sportsbook.shared.ProblemWriter;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.web.PlayerRateLimiter.Bucket;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import tools.jackson.databind.json.JsonMapper;

/**
 * Per-player rate-limit filter for the Player API, applied after JWT authentication. Emits
 * RateLimit-* headers and 429 RATE_LIMIT_EXCEEDED with Retry-After without touching persistence.
 */
public class PlayerRateLimitFilter extends OncePerRequestFilter {

  private final PlayerRateLimiter limiter;
  private final Clock clock;
  private final JsonMapper jsonMapper;
  private final String problemTypeBaseUri;

  public PlayerRateLimitFilter(
      PlayerRateLimiter limiter, Clock clock, JsonMapper jsonMapper, String problemTypeBaseUri) {
    this.limiter = limiter;
    this.clock = clock;
    this.jsonMapper = jsonMapper;
    this.problemTypeBaseUri = problemTypeBaseUri;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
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
    if (!path.startsWith("/v1/")) {
      filterChain.doFilter(request, response);
      return;
    }
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication == null
        || !(authentication.getPrincipal() instanceof AuthenticatedPlayer player)) {
      filterChain.doFilter(request, response);
      return;
    }
    Bucket bucket = resolveBucket(request.getMethod(), path);
    if (bucket == null) {
      filterChain.doFilter(request, response);
      return;
    }
    PlayerRateLimiter.Decision decision = limiter.check(bucket, player.playerId(), clock.instant());
    response.setHeader("RateLimit-Limit", Integer.toString(decision.limit()));
    response.setHeader("RateLimit-Remaining", Integer.toString(decision.remaining()));
    response.setHeader("RateLimit-Reset", Integer.toString(decision.resetSeconds()));
    if (!decision.allowed()) {
      response.setHeader("Retry-After", Integer.toString(decision.resetSeconds()));
      ProblemWriter.write(
          response,
          jsonMapper,
          problemTypeBaseUri,
          HttpStatus.TOO_MANY_REQUESTS,
          SportsbookErrorCode.RATE_LIMIT_EXCEEDED);
      return;
    }
    filterChain.doFilter(request, response);
  }

  private static @Nullable Bucket resolveBucket(String method, String path) {
    if ("POST".equals(method) && "/v1/bets".equals(path)) {
      return Bucket.PLACEMENT;
    }
    if ("GET".equals(method)) {
      return Bucket.READS;
    }
    return null;
  }
}
