package com.gnovoab.casino.shared.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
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

  @Bean
  public SecurityFilterChain securityFilterChain(
      HttpSecurity http,
      Environment env,
      JwtAuthenticationFilter jwtAuthenticationFilter,
      CorsProperties corsProperties,
      CorsConfigurationSource corsConfigurationSource)
      throws Exception {
    boolean isDev = env.acceptsProfiles(Profiles.of("dev"));
    CookieAuthCsrfFilter cookieAuthCsrfFilter = new CookieAuthCsrfFilter(corsProperties);
    return http.cors(cors -> cors.configurationSource(corsConfigurationSource))
        .csrf(AbstractHttpConfigurer::disable)
        .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .exceptionHandling(ex ->
            ex.authenticationEntryPoint((request, response, authException) -> {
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
            }))
        .authorizeHttpRequests(auth -> {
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
          auth.anyRequest().authenticated();
        })
        .addFilterBefore(cookieAuthCsrfFilter, CorsFilter.class)
        .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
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
}
