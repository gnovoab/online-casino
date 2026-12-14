package com.gnovoab.casino.shared.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

  private static final String BEARER_PREFIX = "Bearer ";
  private static final String SELF_EXCLUDED_PROBLEM_JSON =
      "{\"type\":\"https://casino.gnovoab.com/errors/self-excluded\","
          + "\"title\":\"Self-Excluded\","
          + "\"status\":403,"
          + "\"detail\":\"Account is blocked due to active self-exclusion.\","
          + "\"errorCode\":\"SELF_EXCLUDED\"}";

  private final JwtService jwtService;
  private final PlayerAccessStatusPort playerAccessStatusPort;
  private final RefreshCookieSupport refreshCookieSupport;
  private final Set<String> allowedOrigins;

  public JwtAuthenticationFilter(
      JwtService jwtService,
      PlayerAccessStatusPort playerAccessStatusPort,
      RefreshCookieSupport refreshCookieSupport,
      CorsProperties corsProperties) {
    this.jwtService = jwtService;
    this.playerAccessStatusPort = playerAccessStatusPort;
    this.refreshCookieSupport = refreshCookieSupport;
    this.allowedOrigins = Set.copyOf(corsProperties.effectiveAllowedOrigins());
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
    if (authHeader != null && authHeader.startsWith(BEARER_PREFIX)) {
      String token = authHeader.substring(BEARER_PREFIX.length()).trim();
      Optional<AuthenticatedPlayer> verified = jwtService.verifyAccessToken(token);
      if (verified.isPresent()) {
        AuthenticatedPlayer player = verified.get();
        PlayerAccessStatusPort.AccessStatus status =
            playerAccessStatusPort.lookupStatus(player.playerId());
        if (status == PlayerAccessStatusPort.AccessStatus.SELF_EXCLUDED) {
          SecurityConfig.applyShortCircuitCorsHeaders(request, response, allowedOrigins);
          response.setStatus(HttpStatus.FORBIDDEN.value());
          response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
          response.addHeader(
              HttpHeaders.SET_COOKIE, refreshCookieSupport.clearRefreshCookie().toString());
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
}
