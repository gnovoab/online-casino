package com.gnovoab.virtualsports.football.sportsbook.auth;

import com.gnovoab.virtualsports.football.sportsbook.shared.ProblemWriter;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies the player Bearer JWT for /v1/** routes and authenticates the request with ROLE_PLAYER.
 * Constructed explicitly in SecurityConfig (never a @Component). Contains all failures.
 */
public class PlayerJwtAuthenticationFilter extends OncePerRequestFilter {

  private static final String BEARER_PREFIX = "Bearer ";
  private static final PathPattern V1_PATTERN = PathPatternParser.defaultInstance.parse("/v1/**");

  private final PlayerJwtVerifier verifier;
  private final JsonMapper jsonMapper;
  private final String problemTypeBaseUri;

  public PlayerJwtAuthenticationFilter(
      PlayerJwtVerifier verifier, JsonMapper jsonMapper, String problemTypeBaseUri) {
    this.verifier = verifier;
    this.jsonMapper = jsonMapper;
    this.problemTypeBaseUri = problemTypeBaseUri;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    try {
      String path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication().value();
      return !V1_PATTERN.matches(org.springframework.http.server.PathContainer.parsePath(path));
    } catch (IllegalArgumentException ex) {
      return false;
    }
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
    if (!V1_PATTERN.matches(org.springframework.http.server.PathContainer.parsePath(path))) {
      filterChain.doFilter(request, response);
      return;
    }
    String header = request.getHeader(HttpHeaders.AUTHORIZATION);
    if (header == null || !header.startsWith(BEARER_PREFIX)) {
      filterChain.doFilter(request, response);
      return;
    }
    String token = header.substring(BEARER_PREFIX.length());
    PlayerJwtClaims claims;
    try {
      claims = verifier.verify(token);
    } catch (JwksUnavailableException ex) {
      SecurityContextHolder.clearContext();
      ProblemWriter.write(
          response,
          jsonMapper,
          problemTypeBaseUri,
          HttpStatus.SERVICE_UNAVAILABLE,
          SportsbookErrorCode.SERVICE_UNAVAILABLE);
      return;
    } catch (InvalidPlayerTokenException ex) {
      SecurityContextHolder.clearContext();
      ProblemWriter.write(
          response,
          jsonMapper,
          problemTypeBaseUri,
          HttpStatus.UNAUTHORIZED,
          SportsbookErrorCode.UNAUTHORIZED);
      return;
    } catch (RuntimeException ex) {
      SecurityContextHolder.clearContext();
      ProblemWriter.write(
          response,
          jsonMapper,
          problemTypeBaseUri,
          HttpStatus.SERVICE_UNAVAILABLE,
          SportsbookErrorCode.SERVICE_UNAVAILABLE);
      return;
    }
    AuthenticatedPlayer principal = new AuthenticatedPlayer(claims.playerId());
    var authentication =
        new UsernamePasswordAuthenticationToken(
            principal, null, List.of(new SimpleGrantedAuthority("ROLE_PLAYER")));
    SecurityContextHolder.getContext().setAuthentication(authentication);
    filterChain.doFilter(request, response);
  }

  @Nullable
  static String bearerToken(HttpServletRequest request) {
    String header = request.getHeader(HttpHeaders.AUTHORIZATION);
    return header != null && header.startsWith(BEARER_PREFIX)
        ? header.substring(BEARER_PREFIX.length())
        : null;
  }
}
