package com.gnovoab.virtualsports.football.engine.snapshot.security;

import com.gnovoab.virtualsports.football.engine.config.ErrorProperties;
import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotRateLimiter.RateLimitDecision;
import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotReaderVerifier.Status;
import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotReaderVerifier.VerificationResult;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.server.PathContainer;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import tools.jackson.databind.json.JsonMapper;

/**
 * Servlet filter authenticating Snapshot API requests with per-reader RS256 Service JWTs and
 * enforcing the per-reader rate limit. Constructed inside {@code SecurityConfig} (never annotated
 * {@code @Component}). When {@code engine.snapshot.enabled=false} it passes through so the default
 * deny-by-default security chain returns 401.
 */
public final class SnapshotReaderAuthFilter extends OncePerRequestFilter {

  private static final Logger LOG = LoggerFactory.getLogger(SnapshotReaderAuthFilter.class);
  private static final PathPattern SNAPSHOT_PATH =
      PathPatternParser.defaultInstance.parse("/v1/matches/**");
  private static final String AUTHORIZATION = "Authorization";
  private static final String CACHE_CONTROL = "Cache-Control";

  private final SnapshotProperties properties;
  private final SnapshotReaderVerifier verifier;
  private final SnapshotRateLimiter rateLimiter;
  private final ErrorProperties errorProperties;
  private final JsonMapper jsonMapper;

  public SnapshotReaderAuthFilter(
      SnapshotProperties properties,
      SnapshotReaderVerifier verifier,
      SnapshotRateLimiter rateLimiter,
      ErrorProperties errorProperties,
      JsonMapper jsonMapper) {
    this.properties = properties;
    this.verifier = verifier;
    this.rateLimiter = rateLimiter;
    this.errorProperties = errorProperties;
    this.jsonMapper = jsonMapper;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    if (!properties.enabled() || !isSnapshotPath(request)) {
      filterChain.doFilter(request, response);
      return;
    }
    VerificationResult verification;
    try {
      verification = verifier.verify(request.getHeader(AUTHORIZATION));
    } catch (RuntimeException ex) {
      writeProblem(response, SnapshotApiError.UNAUTHORIZED);
      return;
    }
    if (verification.status() == Status.UNAUTHORIZED) {
      writeProblem(response, SnapshotApiError.UNAUTHORIZED);
      return;
    }
    if (verification.status() == Status.FORBIDDEN) {
      writeProblem(response, SnapshotApiError.FORBIDDEN);
      return;
    }
    String readerId = verification.readerId();
    if (readerId == null) {
      writeProblem(response, SnapshotApiError.UNAUTHORIZED);
      return;
    }
    RateLimitDecision decision;
    try {
      decision = rateLimiter.tryAcquire(readerId);
    } catch (RuntimeException ex) {
      writeProblem(response, SnapshotApiError.UNAUTHORIZED);
      return;
    }
    setRateLimitHeaders(response, decision);
    if (!decision.allowed()) {
      response.setHeader("Retry-After", Long.toString(decision.resetSeconds()));
      writeProblem(response, SnapshotApiError.RATE_LIMIT_EXCEEDED);
      return;
    }
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(
        new UsernamePasswordAuthenticationToken(
            readerId,
            null,
            List.of(
                new SimpleGrantedAuthority(
                    "ROLE_" + SnapshotReaderVerifier.SNAPSHOT_READER_SCOPE))));
    SecurityContextHolder.setContext(context);
    try {
      filterChain.doFilter(request, response);
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  private static void setRateLimitHeaders(
      HttpServletResponse response, RateLimitDecision decision) {
    response.setHeader("RateLimit-Limit", Integer.toString(decision.limit()));
    response.setHeader("RateLimit-Remaining", Integer.toString(decision.remaining()));
    response.setHeader("RateLimit-Reset", Long.toString(decision.resetSeconds()));
  }

  private void writeProblem(HttpServletResponse response, SnapshotApiError error) {
    if (response.isCommitted()) {
      return;
    }
    try {
      ProblemDetail problem = error.toProblem(errorProperties);
      response.setStatus(error.status().value());
      response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
      response.setHeader(CACHE_CONTROL, "no-store");
      response.getWriter().write(jsonMapper.writeValueAsString(problem));
    } catch (IOException | RuntimeException ex) {
      LOG.warn(
          "Snapshot auth filter failed to write problem response: {}",
          ex.getClass().getSimpleName());
      writeFallback(response, error);
    }
  }

  private static void writeFallback(HttpServletResponse response, SnapshotApiError error) {
    try {
      if (response.isCommitted()) {
        return;
      }
      response.resetBuffer();
      response.setStatus(error.status().value());
      response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
      response.setHeader(CACHE_CONTROL, "no-store");
      response
          .getWriter()
          .write(
              "{\"title\":\""
                  + error.title()
                  + "\",\"status\":"
                  + error.status().value()
                  + ",\"detail\":\""
                  + error.detail()
                  + "\",\"errorCode\":\""
                  + error.name()
                  + "\"}");
    } catch (IOException ignored) {
      LOG.debug("Snapshot auth filter fallback write failed");
    }
  }

  private static boolean isSnapshotPath(HttpServletRequest request) {
    try {
      PathContainer path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
      return SNAPSHOT_PATH.matches(path);
    } catch (IllegalArgumentException ex) {
      return false;
    }
  }
}
