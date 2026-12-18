package com.gnovoab.virtualsports.football.sportsbook.config;

import com.gnovoab.virtualsports.football.sportsbook.auth.PlayerJwtAuthenticationFilter;
import com.gnovoab.virtualsports.football.sportsbook.auth.PlayerJwtVerifier;
import com.gnovoab.virtualsports.football.sportsbook.shared.ProblemWriter;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.web.CorrelationIdFilter;
import com.gnovoab.virtualsports.football.sportsbook.web.PlayerRateLimitFilter;
import com.gnovoab.virtualsports.football.sportsbook.web.PlayerRateLimiter;
import com.gnovoab.virtualsports.football.sportsbook.web.RequestBodyLimitFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import tools.jackson.databind.json.JsonMapper;

@Configuration
public class SecurityConfig {

  static final String DEFAULT_PROBLEM_TYPE_BASE_URI = "https://online-casino.gnovoab.com/errors";

  private static final List<PathPattern> API_DOCS_PATTERNS =
      List.of(
          PathPatternParser.defaultInstance.parse("/v3/api-docs"),
          PathPatternParser.defaultInstance.parse("/v3/api-docs/**"),
          PathPatternParser.defaultInstance.parse("/v3/api-docs.yaml"),
          PathPatternParser.defaultInstance.parse("/swagger-ui"),
          PathPatternParser.defaultInstance.parse("/swagger-ui/**"),
          PathPatternParser.defaultInstance.parse("/swagger-ui.html"));

  @Bean
  public SecurityFilterChain securityFilterChain(
      HttpSecurity http,
      Environment env,
      JsonMapper jsonMapper,
      PlayerJwtVerifier playerJwtVerifier,
      PlayerRateLimiter playerRateLimiter,
      Clock clock)
      throws Exception {
    boolean isDev = env.acceptsProfiles(Profiles.of("dev"));
    String problemTypeBaseUri =
        env.getProperty("football.errors.problem-type-base-uri", DEFAULT_PROBLEM_TYPE_BASE_URI);
    CorrelationIdFilter correlationIdFilter =
        new CorrelationIdFilter(jsonMapper, problemTypeBaseUri);
    PlayerJwtAuthenticationFilter playerJwtFilter =
        new PlayerJwtAuthenticationFilter(playerJwtVerifier, jsonMapper, problemTypeBaseUri);
    PlayerRateLimitFilter rateLimitFilter =
        new PlayerRateLimitFilter(playerRateLimiter, clock, jsonMapper, problemTypeBaseUri);
    RequestBodyLimitFilter requestBodyLimitFilter =
        new RequestBodyLimitFilter(jsonMapper, problemTypeBaseUri);
    return http.csrf(AbstractHttpConfigurer::disable)
        .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .exceptionHandling(ex ->
            ex.authenticationEntryPoint(
                    (request, response, authException) -> {
                      if (isApiDocsPath(request)) {
                        response.setStatus(HttpStatus.FORBIDDEN.value());
                        return;
                      }
                      ProblemWriter.write(
                          response,
                          jsonMapper,
                          problemTypeBaseUri,
                          HttpStatus.UNAUTHORIZED,
                          SportsbookErrorCode.UNAUTHORIZED);
                    })
                .accessDeniedHandler((request, response, accessDeniedException) ->
                    ProblemWriter.write(
                        response,
                        jsonMapper,
                        problemTypeBaseUri,
                        HttpStatus.FORBIDDEN,
                        "Forbidden",
                        "Access is denied.",
                        "UNAUTHORIZED")))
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
          auth.requestMatchers("/v1/**").hasRole("PLAYER");
          auth.anyRequest().authenticated();
        })
        .addFilterBefore(playerJwtFilter, UsernamePasswordAuthenticationFilter.class)
        .addFilterBefore(correlationIdFilter, PlayerJwtAuthenticationFilter.class)
        .addFilterAfter(rateLimitFilter, PlayerJwtAuthenticationFilter.class)
        .addFilterAfter(requestBodyLimitFilter, PlayerRateLimitFilter.class)
        .build();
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
