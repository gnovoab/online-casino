package com.gnovoab.casino.slot.auth;

import com.gnovoab.casino.slot.shared.ApiErrorCode;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;

/**
 * Stateless player Bearer authentication filter wired in {@code SecurityConfig} (never a
 * {@code @Component}). Missing credentials continue unauthenticated so public routes still work;
 * rejected tokens return 401 and an unavailable JWKS returns fail-closed 503.
 */
public final class PlayerJwtAuthenticationFilter extends OncePerRequestFilter {

  public static final String ROLE_PLAYER = "ROLE_PLAYER";
  private static final Logger LOG = LoggerFactory.getLogger(PlayerJwtAuthenticationFilter.class);
  private static final String BEARER_PREFIX = "Bearer ";

  private final PlayerJwtVerifier verifier;

  public PlayerJwtAuthenticationFilter(PlayerJwtVerifier verifier) {
    this.verifier = verifier;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    if (request.getDispatcherType() == DispatcherType.ERROR) {
      return true;
    }
    try {
      String path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication().value();
      return !path.startsWith("/v1/slots/");
    } catch (RuntimeException ex) {
      return false;
    }
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
    if (authorization == null) {
      filterChain.doFilter(request, response);
      return;
    }
    if (!authorization.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
      writeProblem(response, ApiErrorCode.UNAUTHORIZED);
      return;
    }
    String token = authorization.substring(BEARER_PREFIX.length());
    PlayerVerificationResult result;
    try {
      result = verifier.verify(token);
    } catch (RuntimeException ex) {
      LOG.warn("Player token verification failed unexpectedly: {}", ex.getClass().getName());
      result = PlayerVerificationResult.Unavailable.INSTANCE;
    }
    if (result instanceof PlayerVerificationResult.Rejected) {
      writeProblem(response, ApiErrorCode.UNAUTHORIZED);
      return;
    }
    if (result instanceof PlayerVerificationResult.Unavailable) {
      response.setHeader(HttpHeaders.RETRY_AFTER, "2");
      writeProblem(response, ApiErrorCode.SERVICE_UNAVAILABLE);
      return;
    }
    PlayerPrincipal principal = ((PlayerVerificationResult.Verified) result).principal();
    UsernamePasswordAuthenticationToken authentication =
        new UsernamePasswordAuthenticationToken(
            principal, null, List.of(new SimpleGrantedAuthority(ROLE_PLAYER)));
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(authentication);
    SecurityContextHolder.setContext(context);
    try {
      filterChain.doFilter(request, response);
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  private static void writeProblem(HttpServletResponse response, ApiErrorCode code)
      throws IOException {
    HttpStatus status = HttpStatus.valueOf(code.httpStatus());
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    response.getWriter().write(problemJson(code, status));
  }

  private static String problemJson(ApiErrorCode code, HttpStatus status) {
    String detail =
        switch (code) {
          case UNAUTHORIZED -> "Missing, invalid, or expired authentication credentials.";
          case SERVICE_UNAVAILABLE ->
              "The service is temporarily unavailable. Retry with the same Idempotency-Key.";
          default -> code.title() + ".";
        };
    return "{\"type\":\""
        + code.typeUri()
        + "\",\"title\":\""
        + code.title()
        + "\",\"status\":"
        + status.value()
        + ",\"detail\":\""
        + detail
        + "\",\"errorCode\":\""
        + code.code()
        + "\"}";
  }
}
