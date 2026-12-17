package com.gnovoab.virtualsports.football.engine.config;

import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotApiError;
import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotProperties;
import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotRateLimiter;
import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotReaderAuthFilter;
import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotReaderVerifier;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.server.PathContainer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import tools.jackson.databind.json.JsonMapper;

@Configuration
public class SecurityConfig {

  private static final List<PathPattern> API_DOCS_PATTERNS =
      List.of(
          PathPatternParser.defaultInstance.parse("/v3/api-docs"),
          PathPatternParser.defaultInstance.parse("/v3/api-docs/**"),
          PathPatternParser.defaultInstance.parse("/v3/api-docs.yaml"),
          PathPatternParser.defaultInstance.parse("/swagger-ui"),
          PathPatternParser.defaultInstance.parse("/swagger-ui/**"),
          PathPatternParser.defaultInstance.parse("/swagger-ui.html"));
  private static final PathPattern SNAPSHOT_PATTERN =
      PathPatternParser.defaultInstance.parse("/v1/matches/**");

  @Bean
  public SecurityFilterChain securityFilterChain(
      HttpSecurity http,
      Environment env,
      JsonMapper jsonMapper,
      ErrorProperties errorProperties,
      SnapshotProperties snapshotProperties,
      SnapshotReaderVerifier snapshotReaderVerifier,
      SnapshotRateLimiter snapshotRateLimiter)
      throws Exception {
    boolean isDev = env.acceptsProfiles(Profiles.of("dev"));
    SnapshotReaderAuthFilter snapshotFilter =
        new SnapshotReaderAuthFilter(
            snapshotProperties,
            snapshotReaderVerifier,
            snapshotRateLimiter,
            errorProperties,
            jsonMapper);
    return http.csrf(AbstractHttpConfigurer::disable)
        .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .addFilterBefore(snapshotFilter, AuthorizationFilter.class)
        .exceptionHandling(ex ->
            ex.authenticationEntryPoint((request, response, authException) -> {
              if (isApiDocsPath(request)) {
                response.setStatus(HttpStatus.FORBIDDEN.value());
                return;
              }
              if (isSnapshotPath(request)) {
                writeProblem(
                    response,
                    jsonMapper,
                    SnapshotApiError.UNAUTHORIZED.toProblem(errorProperties),
                    true);
                return;
              }
              writeProblem(
                  response,
                  jsonMapper,
                  ApiProblems.create(
                      errorProperties.problemTypeBaseUri(),
                      HttpStatus.UNAUTHORIZED,
                      "UNAUTHORIZED",
                      "Unauthorized",
                      "Missing, invalid, or expired authentication credentials."),
                  false);
            }))
        .authorizeHttpRequests(auth -> {
          auth.requestMatchers("/actuator/health", "/actuator/health/**").permitAll();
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
        .build();
  }

  private static void writeProblem(
      HttpServletResponse response,
      JsonMapper jsonMapper,
      ProblemDetail problem,
      boolean cacheNoStore)
      throws IOException {
    response.setStatus(HttpStatus.UNAUTHORIZED.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    if (cacheNoStore) {
      response.setHeader("Cache-Control", "no-store");
    }
    response.getWriter().write(jsonMapper.writeValueAsString(problem));
  }

  private static boolean isSnapshotPath(HttpServletRequest request) {
    PathContainer path;
    try {
      path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
    } catch (IllegalArgumentException ex) {
      return false;
    }
    return SNAPSHOT_PATTERN.matches(path);
  }

  /**
   * Matches decoded application paths (never raw {@code getRequestURI()}) so percent-encoded
   * API-doc paths cannot be classified inconsistently with the security matchers.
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
