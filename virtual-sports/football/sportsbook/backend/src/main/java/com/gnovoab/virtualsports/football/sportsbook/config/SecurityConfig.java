package com.gnovoab.virtualsports.football.sportsbook.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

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

  @Bean
  public SecurityFilterChain securityFilterChain(HttpSecurity http, Environment env)
      throws Exception {
    boolean isDev = env.acceptsProfiles(Profiles.of("dev"));
    return http.csrf(AbstractHttpConfigurer::disable)
        .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .exceptionHandling(ex ->
            ex.authenticationEntryPoint((request, response, authException) -> {
              if (isApiDocsPath(request)) {
                response.setStatus(HttpStatus.FORBIDDEN.value());
                return;
              }
              writeProblem(
                  response,
                  HttpStatus.UNAUTHORIZED,
                  "Unauthorized",
                  "Missing, invalid, or expired authentication credentials.",
                  "UNAUTHORIZED");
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
      HttpStatus status,
      String title,
      String detail,
      String errorCode)
      throws java.io.IOException {
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response
        .getWriter()
        .write(
            "{\"type\":\"https://online-casino.gnovoab.com/errors/"
                + errorCode.toLowerCase(java.util.Locale.ROOT)
                + "\",\"title\":\""
                + title
                + "\",\"status\":"
                + status.value()
                + ",\"detail\":\""
                + detail
                + "\",\"errorCode\":\""
                + errorCode
                + "\"}");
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
