package com.gnovoab.casino.shared.security;

import com.gnovoab.casino.shared.web.RateLimitProperties;
import com.gnovoab.casino.wallet.config.WalletProperties;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

@Configuration
public class SecurityConfig {

  private static final Logger LOG = LoggerFactory.getLogger(SecurityConfig.class);

  @jakarta.annotation.PostConstruct
  public void init() {
    LOG.info("SecurityConfig loaded");
  }

  private static final List<String> ALLOWED_CORS_HEADERS =
      List.of(
          HttpHeaders.AUTHORIZATION,
          HttpHeaders.CONTENT_TYPE,
          "Idempotency-Key",
          "X-Correlation-Id",
          CookieAuthCsrfFilter.CLIENT_HEADER_NAME);

  private static final List<String> EXPOSED_CORS_HEADERS =
      List.of(
          "X-Correlation-Id",
          "RateLimit-Limit",
          "RateLimit-Remaining",
          "RateLimit-Reset",
          HttpHeaders.RETRY_AFTER);

  private static final String EXPOSED_CORS_HEADERS_VALUE = String.join(", ", EXPOSED_CORS_HEADERS);

  private static final List<PathPattern> API_DOCS_PATTERNS =
      List.of(
          PathPatternParser.defaultInstance.parse("/v3/api-docs"),
          PathPatternParser.defaultInstance.parse("/v3/api-docs/**"),
          PathPatternParser.defaultInstance.parse("/v3/api-docs.yaml"),
          PathPatternParser.defaultInstance.parse("/swagger-ui"),
          PathPatternParser.defaultInstance.parse("/swagger-ui/**"),
          PathPatternParser.defaultInstance.parse("/swagger-ui.html"));

  private static final PathPattern INTERNAL_PATTERN =
      PathPatternParser.defaultInstance.parse("/v1/internal/**");

  /**
   * Emits {@code Vary: Origin} on short-circuit filter responses (429 / 403) and attaches CORS
   * credentials/allow-origin headers only when a single incoming {@code Origin} header exactly
   * matches the configured allowlist (SEC-5 / PD-3).
   */
  public static void applyShortCircuitCorsHeaders(
      HttpServletRequest request, HttpServletResponse response, Set<String> allowedOrigins) {
    response.addHeader(HttpHeaders.VARY, HttpHeaders.ORIGIN);
    String origin = CookieAuthCsrfFilter.singleHeaderValue(request, HttpHeaders.ORIGIN);
    if (origin != null && allowedOrigins.contains(origin)) {
      response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin);
      response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true");
      response.setHeader(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, EXPOSED_CORS_HEADERS_VALUE);
    }
  }

  @Bean
  public PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder();
  }

  @Bean
  public CorsConfigurationSource corsConfigurationSource(CorsProperties corsProperties) {
    CorsConfiguration config = new CorsConfiguration();
    config.setAllowedOrigins(corsProperties.effectiveAllowedOrigins());
    config.setAllowCredentials(true);
    config.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
    config.setAllowedHeaders(ALLOWED_CORS_HEADERS);
    config.setExposedHeaders(EXPOSED_CORS_HEADERS);

    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", config);
    return source;
  }

  /**
   * Chain 1 (@Order(1)): Protects /v1/internal/** with service-to-service JWT authentication.
   * Always registered. When internal-services.enabled=false, denies all access to /v1/internal/**.
   * CORS disabled, CSRF disabled, anonymous disabled, stateless. Adds per-serviceId rate limiting +
   * bulkhead, and response header guard ensuring Cache-Control: no-store on EVERY /v1/internal/**
   * response.
   */
  @Bean
  @Order(1)
  public SecurityFilterChain internalApiFilterChain(
      HttpSecurity http,
      InternalSecurityProperties internalSecurityProperties,
      WalletProperties walletProperties,
      Clock clock,
      @org.springframework.beans.factory.annotation.Value(
              "${spring.datasource.hikari.maximum-pool-size:10}")
          int maxPoolSize)
      throws Exception {
    boolean enabled = internalSecurityProperties.enabled();

    http.securityMatcher("/v1/internal/**")
        .cors(AbstractHttpConfigurer::disable)
        .csrf(AbstractHttpConfigurer::disable)
        .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .anonymous(AbstractHttpConfigurer::disable)
        .exceptionHandling(ex ->
            ex.authenticationEntryPoint(
                    (request, response, authException) -> {
                      response.setStatus(HttpStatus.UNAUTHORIZED.value());
                      response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                      response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
                      response
                          .getWriter()
                          .write(
                              "{\"type\":\"https://casino.gnovoab.com/errors/unauthorized\","
                                  + "\"title\":\"Unauthorized\","
                                  + "\"status\":401,"
                                  + "\"detail\":\"Missing, invalid, or expired internal service authentication credentials.\","
                                  + "\"errorCode\":\"UNAUTHORIZED\"}");
                    })
                .accessDeniedHandler((request, response, accessDeniedException) -> {
                  response.setStatus(HttpStatus.FORBIDDEN.value());
                  response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                  response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
                  response
                      .getWriter()
                      .write(
                          "{\"type\":\"https://casino.gnovoab.com/errors/forbidden\","
                              + "\"title\":\"Forbidden\","
                              + "\"status\":403,"
                              + "\"detail\":\"Caller does not have permission to access internal wallet endpoints.\","
                              + "\"errorCode\":\"FORBIDDEN\"}");
                }))
        .authorizeHttpRequests(auth -> {
          if (enabled) {
            auth.anyRequest().hasRole("GAME_SERVICE");
          } else {
            auth.anyRequest().denyAll();
          }
        });
    if (enabled) {
      InternalServiceJwtAuthenticationFilter internalServiceJwtAuthenticationFilter =
          new InternalServiceJwtAuthenticationFilter(
              internalSecurityProperties, walletProperties, clock);
      InternalRefundAuditFilter internalRefundAuditFilter = new InternalRefundAuditFilter();
      InternalRouteAuthorizationFilter internalRouteAuthorizationFilter =
          new InternalRouteAuthorizationFilter();
      InternalRateLimitFilter internalRateLimitFilter =
          new InternalRateLimitFilter(internalSecurityProperties, clock, maxPoolSize);
      InternalBodyCapFilter internalBodyCapFilter =
          new InternalBodyCapFilter(internalSecurityProperties.maxBodyBytes());
      http.addFilterBefore(
              internalServiceJwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
          .addFilterAfter(internalRefundAuditFilter, InternalServiceJwtAuthenticationFilter.class)
          .addFilterAfter(internalRouteAuthorizationFilter, InternalRefundAuditFilter.class)
          .addFilterAfter(internalRateLimitFilter, InternalRouteAuthorizationFilter.class)
          .addFilterAfter(internalBodyCapFilter, InternalRateLimitFilter.class);
    }
    // Response header guard: ensure Cache-Control: no-store on every /v1/internal/** response
    http.addFilterAfter(
        new InternalCacheControlFilter(), UsernamePasswordAuthenticationFilter.class);
    return http.build();
  }

  /**
   * Chain 2 (@Order(2)): Protects player-facing routes and public endpoints. Adds explicit
   * permitAll for GET /.well-known/jwks.json. Explicit denyAll for /v1/internal/** as
   * belt-and-suspenders. Tightens catch-all to hasRole("PLAYER"). Handles DispatcherType.ERROR
   * securely (permit only internal error dispatches, never direct external calls to /error).
   */
  @Bean
  @Order(2)
  public SecurityFilterChain playerApiFilterChain(
      HttpSecurity http,
      Environment env,
      JwtService jwtService,
      PlayerAccessStatusPort playerAccessStatusPort,
      RefreshCookieSupport refreshCookieSupport,
      CorsProperties corsProperties,
      CorsConfigurationSource corsConfigurationSource,
      RateLimitProperties rateLimitProperties,
      Clock clock)
      throws Exception {
    // Preview is isolated from dev-only permitAll posture even if both profiles are activated.
    boolean isDev =
        env.acceptsProfiles(Profiles.of("dev")) && !env.acceptsProfiles(Profiles.of("preview"));
    CookieAuthCsrfFilter cookieAuthCsrfFilter = new CookieAuthCsrfFilter(corsProperties);
    JwtAuthenticationFilter jwtAuthenticationFilter =
        new JwtAuthenticationFilter(jwtService, playerAccessStatusPort, refreshCookieSupport);
    PlayerRateLimitFilter playerRateLimitFilter =
        new PlayerRateLimitFilter(rateLimitProperties, corsProperties, clock);

    return http.cors(cors -> cors.configurationSource(corsConfigurationSource))
        .csrf(AbstractHttpConfigurer::disable)
        .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .exceptionHandling(ex ->
            ex.authenticationEntryPoint(
                    (request, response, authException) -> {
                      if (isApiDocsPath(request)) {
                        response.setStatus(HttpStatus.FORBIDDEN.value());
                        return;
                      }
                      response.setStatus(HttpStatus.UNAUTHORIZED.value());
                      response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                      response
                          .getWriter()
                          .write(
                              "{\"type\":\"https://casino.gnovoab.com/errors/unauthorized\","
                                  + "\"title\":\"Unauthorized\","
                                  + "\"status\":401,"
                                  + "\"detail\":\"Missing, invalid, or expired authentication credentials.\","
                                  + "\"errorCode\":\"UNAUTHORIZED\"}");
                    })
                .accessDeniedHandler((request, response, accessDeniedException) -> {
                  response.setStatus(HttpStatus.FORBIDDEN.value());
                  response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                  response
                      .getWriter()
                      .write(
                          "{\"type\":\"https://casino.gnovoab.com/errors/forbidden\","
                              + "\"title\":\"Forbidden\","
                              + "\"status\":403,"
                              + "\"detail\":\"Access denied.\","
                              + "\"errorCode\":\"FORBIDDEN\"}");
                }))
        .authorizeHttpRequests(auth -> {
          // Container ERROR dispatches may render /error; direct external REQUEST /error still
          // requires ROLE_PLAYER (TM-M5).
          auth.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll();
          auth.requestMatchers("/actuator/health", "/actuator/health/**").permitAll();
          auth.requestMatchers(HttpMethod.GET, "/v1/lobby/games").permitAll();
          // ADR-006 §3.1 (D2): public JWKS discovery (GET-only; non-GET fails closed 401/405).
          auth.requestMatchers(HttpMethod.GET, "/.well-known/jwks.json").permitAll();
          auth.requestMatchers(
                  HttpMethod.POST,
                  "/v1/auth/register",
                  "/v1/auth/login",
                  "/v1/auth/refresh",
                  "/v1/auth/logout")
              .permitAll();
          // Belt-and-suspenders: explicitly deny /v1/internal/** on this chain
          auth.requestMatchers("/v1/internal/**").denyAll();
          if (isDev) {
            auth.requestMatchers(
                    "/v3/api-docs",
                    "/v3/api-docs/**",
                    "/v3/api-docs.yaml",
                    "/swagger-ui/**",
                    "/swagger-ui.html",
                    "/actuator/prometheus")
                .permitAll();
          } else {
            auth.requestMatchers(
                    "/v3/api-docs",
                    "/v3/api-docs/**",
                    "/v3/api-docs.yaml",
                    "/swagger-ui/**",
                    "/swagger-ui.html")
                .denyAll();
          }
          // All remaining routes require ROLE_PLAYER
          auth.anyRequest().hasRole("PLAYER");
        })
        .addFilterBefore(cookieAuthCsrfFilter, CorsFilter.class)
        .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
        .addFilterAfter(playerRateLimitFilter, JwtAuthenticationFilter.class)
        .build();
  }

  /**
   * Matches decoded application paths (SEC-1) instead of raw {@code getRequestURI()}, so
   * percent-encoded API-docs paths cannot be classified inconsistently with the security matchers.
   */
  private static boolean isApiDocsPath(HttpServletRequest request) {
    PathContainer path;
    try {
      path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
    } catch (IllegalArgumentException ex) {
      return false;
    }
    return API_DOCS_PATTERNS.stream().anyMatch(pattern -> pattern.matches(path));
  }

  /**
   * Filter that ensures {@code Cache-Control: no-store} on every response for /v1/internal/**
   * routes. Runs after authentication/authorization so it applies to 200, 4xx, and 5xx responses.
   */
  public static class InternalCacheControlFilter implements Filter {
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
        throws IOException, ServletException {
      HttpServletResponse httpResponse = (HttpServletResponse) response;
      HttpServletRequest httpRequest = (HttpServletRequest) request;
      try {
        PathContainer path =
            ServletRequestPathUtils.parseAndCache(httpRequest).pathWithinApplication();
        if (INTERNAL_PATTERN.matches(path)) {
          httpResponse.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        }
      } catch (IllegalArgumentException ignored) {
        // Malformed path - still apply no-store for safety
        httpResponse.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
      }
      chain.doFilter(request, response);
    }
  }
}
