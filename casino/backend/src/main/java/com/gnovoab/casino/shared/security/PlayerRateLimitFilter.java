package com.gnovoab.casino.shared.security;

import com.gnovoab.casino.shared.web.FixedWindowCounter;
import com.gnovoab.casino.shared.web.RateLimitFilter;
import com.gnovoab.casino.shared.web.RateLimitProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * Per-player rate limiting for wallet mutations and self-exclusion (AC-NFR-1, board #34).
 *
 * <p>Runs in the player security chain after {@link JwtAuthenticationFilter}, so the bucket is
 * always keyed on the verified JWT principal and never on a body, query, or header identifier.
 * Unauthenticated requests ({@code 401}) and self-excluded requests ({@code 403}) short-circuit
 * before this filter, preserving authentication and compliance ordering and never charging a
 * player's budget from an unverified request. {@code RateLimit-Limit}, {@code RateLimit-Remaining},
 * and {@code RateLimit-Reset} are written before the chain continues so every downstream response
 * (success and business errors) carries them.
 *
 * <p>Deposits and withdrawals share one 30 req/min per-player wallet-mutation budget (AC-NFR-1
 * names wallet mutations as a single limit); self-exclusion has its own 5 req/min per-player
 * budget. Keys are HMAC-SHA256 digests under a per-process random key so raw player identifiers are
 * never held as in-memory map keys, matching {@code AccountLoginRateLimiter}.
 *
 * <p>NOT annotated with {@code @Component} — instantiated directly in {@link SecurityConfig} to
 * satisfy the ArchUnit rule forbidding Spring stereotypes on filters in {@code
 * ..shared.security..}.
 */
public class PlayerRateLimitFilter extends OncePerRequestFilter {

  public static final String HEADER_LIMIT = RateLimitFilter.HEADER_LIMIT;
  public static final String HEADER_REMAINING = RateLimitFilter.HEADER_REMAINING;
  public static final String HEADER_RESET = RateLimitFilter.HEADER_RESET;

  private static final Logger LOG = LoggerFactory.getLogger(PlayerRateLimitFilter.class);
  private static final String HMAC_ALGORITHM = "HmacSHA256";

  private static final String CANONICAL_WALLET_MUTATIONS = "wallet-mutations";
  private static final String CANONICAL_SELF_EXCLUSION = "/v1/players/me/self-exclusions";

  private static final PathPattern DEPOSITS_PATTERN =
      PathPatternParser.defaultInstance.parse("/v1/wallets/me/deposits");
  private static final PathPattern WITHDRAWALS_PATTERN =
      PathPatternParser.defaultInstance.parse("/v1/wallets/me/withdrawals");
  private static final PathPattern SELF_EXCLUSION_PATTERN =
      PathPatternParser.defaultInstance.parse(CANONICAL_SELF_EXCLUSION);

  private static final String RATE_LIMIT_PROBLEM_JSON =
      "{\"type\":\"https://casino.gnovoab.com/errors/rate-limit-exceeded\","
          + "\"title\":\"Too Many Requests\","
          + "\"status\":429,"
          + "\"detail\":\"Rate limit exceeded. Please retry later.\","
          + "\"errorCode\":\"RATE_LIMIT_EXCEEDED\"}";

  private static final String SERVICE_UNAVAILABLE_PROBLEM_JSON =
      "{\"type\":\"https://casino.gnovoab.com/errors/service-unavailable\","
          + "\"title\":\"Service Unavailable\","
          + "\"status\":503,"
          + "\"detail\":\"Service temporarily unavailable. Please retry shortly.\","
          + "\"errorCode\":\"SERVICE_UNAVAILABLE\"}";

  private static final String MALFORMED_PATH_PROBLEM_JSON =
      "{\"type\":\"https://casino.gnovoab.com/errors/malformed-request-path\","
          + "\"title\":\"Bad Request\","
          + "\"status\":400,"
          + "\"detail\":\"Request path contains malformed percent-encoding.\","
          + "\"errorCode\":\"MALFORMED_REQUEST_PATH\"}";

  private final RateLimitProperties properties;
  private final Set<String> allowedOrigins;
  private final FixedWindowCounter counters;
  private final SecretKeySpec hmacKey;

  public PlayerRateLimitFilter(
      RateLimitProperties properties, CorsProperties corsProperties, Clock clock) {
    this.properties = properties;
    this.allowedOrigins = Set.copyOf(corsProperties.effectiveAllowedOrigins());
    this.counters = new FixedWindowCounter(clock, properties.windowSeconds());
    byte[] key = new byte[32];
    new SecureRandom().nextBytes(key);
    this.hmacKey = new SecretKeySpec(key, HMAC_ALGORITHM);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    RouteLimit routeLimit;
    try {
      routeLimit = resolveRouteLimit(request);
    } catch (IllegalArgumentException ex) {
      writeProblem(
          response,
          HttpStatus.BAD_REQUEST,
          MALFORMED_PATH_PROBLEM_JSON,
          /* retryAfterSeconds= */ null);
      return;
    }

    if (!properties.enabled() || routeLimit == null) {
      filterChain.doFilter(request, response);
      return;
    }

    UUID playerId = authenticatedPlayerId();
    if (playerId == null) {
      // No verified player identity yet (401/403 ordering): never charge a player bucket here.
      filterChain.doFilter(request, response);
      return;
    }

    String bucketKey = routeLimit.canonicalRoute() + ":" + playerKey(playerId);
    try {
      FixedWindowCounter.Hit hit = counters.hit(bucketKey);
      int currentCount = hit.count();
      long resetSeconds = hit.resetSeconds();
      int limit = routeLimit.limit();
      int remaining = Math.max(0, limit - currentCount);

      response.setHeader(HEADER_LIMIT, String.valueOf(limit));
      response.setHeader(HEADER_REMAINING, String.valueOf(remaining));
      response.setHeader(HEADER_RESET, String.valueOf(resetSeconds));

      if (currentCount > limit) {
        applyShortCircuitCorsHeaders(request, response);
        writeProblem(response, HttpStatus.TOO_MANY_REQUESTS, RATE_LIMIT_PROBLEM_JSON, resetSeconds);
        return;
      }
    } catch (RuntimeException ex) {
      LOG.warn("Player rate-limit counter failed: {}", ex.getClass().getName());
      // Mirror the 429 short-circuit: browsers need CORS headers to surface the 503 body.
      // Guarded because the helper re-reads Origin and may itself fail.
      try {
        applyShortCircuitCorsHeaders(request, response);
      } catch (RuntimeException ignored) {
        // Best-effort CORS only; the 503 response below is written regardless.
      }
      writeProblem(
          response,
          HttpStatus.SERVICE_UNAVAILABLE,
          SERVICE_UNAVAILABLE_PROBLEM_JSON,
          /* retryAfterSeconds= */ null);
      return;
    }

    filterChain.doFilter(request, response);
  }

  public void reset() {
    counters.reset();
  }

  int trackedBucketCount() {
    return counters.size();
  }

  private void writeProblem(
      HttpServletResponse response,
      HttpStatus status,
      String problemJson,
      @Nullable Long retryAfterSeconds)
      throws IOException {
    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    response.setStatus(status.value());
    if (retryAfterSeconds != null) {
      response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
    }
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.getWriter().write(problemJson);
  }

  private void applyShortCircuitCorsHeaders(
      HttpServletRequest request, HttpServletResponse response) {
    if (response.getHeader(HttpHeaders.VARY) == null) {
      SecurityConfig.applyShortCircuitCorsHeaders(request, response, allowedOrigins);
    }
  }

  private static @Nullable UUID authenticatedPlayerId() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication == null
        || !authentication.isAuthenticated()
        || !(authentication.getPrincipal() instanceof AuthenticatedPlayer player)) {
      return null;
    }
    return player.playerId();
  }

  private @Nullable RouteLimit resolveRouteLimit(HttpServletRequest request) {
    PathContainer path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
    if (!HttpMethod.POST.matches(request.getMethod())) {
      return null;
    }
    if (DEPOSITS_PATTERN.matches(path) || WITHDRAWALS_PATTERN.matches(path)) {
      return new RouteLimit(
          CANONICAL_WALLET_MUTATIONS, properties.walletMutationPerPlayerPerMinute());
    }
    if (SELF_EXCLUSION_PATTERN.matches(path)) {
      return new RouteLimit(CANONICAL_SELF_EXCLUSION, properties.selfExclusionPerPlayerPerMinute());
    }
    return null;
  }

  String playerKey(UUID playerId) {
    try {
      Mac mac = Mac.getInstance(HMAC_ALGORITHM);
      mac.init(hmacKey);
      return HexFormat.of()
          .formatHex(mac.doFinal(playerId.toString().getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("HmacSHA256 unavailable", ex);
    }
  }

  private record RouteLimit(String canonicalRoute, int limit) {}
}
