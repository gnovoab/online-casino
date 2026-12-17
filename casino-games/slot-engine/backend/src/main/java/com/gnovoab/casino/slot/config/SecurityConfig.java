package com.gnovoab.casino.slot.config;

import com.gnovoab.casino.slot.auth.PlayerJwtAuthenticationFilter;
import com.gnovoab.casino.slot.auth.PlayerJwtVerifier;
import com.gnovoab.casino.slot.shared.CorrelationIdFilter;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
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
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

@Configuration
public class SecurityConfig {

  private static final String UNAUTHORIZED_PROBLEM_JSON =
      "{\"type\":\"https://casino.gnovoab.com/errors/unauthorized\","
          + "\"title\":\"Unauthorized\","
          + "\"status\":401,"
          + "\"detail\":\"Missing, invalid, or expired authentication credentials.\","
          + "\"errorCode\":\"UNAUTHORIZED\"}";

  private static final String FORBIDDEN_PROBLEM_JSON =
      "{\"type\":\"https://casino.gnovoab.com/errors/forbidden\","
          + "\"title\":\"Forbidden\","
          + "\"status\":403,"
          + "\"detail\":\"Access to this resource is forbidden.\","
          + "\"errorCode\":\"FORBIDDEN\"}";

  private static final List<PathPattern> API_DOCS_PATTERNS =
      List.of(
          PathPatternParser.defaultInstance.parse("/v3/api-docs"),
          PathPatternParser.defaultInstance.parse("/v3/api-docs/**"),
          PathPatternParser.defaultInstance.parse("/v3/api-docs.yaml"),
          PathPatternParser.defaultInstance.parse("/swagger-ui"),
          PathPatternParser.defaultInstance.parse("/swagger-ui/**"),
          PathPatternParser.defaultInstance.parse("/swagger-ui.html"));

  // Constructed here, never @Component/@Service (ADR-006 TM-H3 lesson: prevents accidental
  // servlet auto-registration and keeps filter wiring explicit).
  @Bean
  public FilterRegistrationBean<CorrelationIdFilter> correlationIdFilter() {
    FilterRegistrationBean<CorrelationIdFilter> registration =
        new FilterRegistrationBean<>(new CorrelationIdFilter());
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
    registration.addUrlPatterns("/*");
    return registration;
  }

  @Bean
  public SecurityFilterChain securityFilterChain(
      HttpSecurity http, Environment env, PlayerJwtVerifier playerJwtVerifier) throws Exception {
    boolean isDev = env.acceptsProfiles(Profiles.of("dev"));
    // Constructed here, never @Component/@Service (prevents accidental auto-registration).
    PlayerJwtAuthenticationFilter playerJwtFilter =
        new PlayerJwtAuthenticationFilter(playerJwtVerifier);
    return http.csrf(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .addFilterBefore(playerJwtFilter, UsernamePasswordAuthenticationFilter.class)
        .exceptionHandling(ex ->
            ex.authenticationEntryPoint(
                    (request, response, authException) -> {
                      if (isApiDocsPath(request)) {
                        writeProblem(response, HttpStatus.FORBIDDEN, FORBIDDEN_PROBLEM_JSON);
                        return;
                      }
                      writeProblem(response, HttpStatus.UNAUTHORIZED, UNAUTHORIZED_PROBLEM_JSON);
                    })
                .accessDeniedHandler((request, response, accessDeniedException) ->
                    writeProblem(response, HttpStatus.FORBIDDEN, FORBIDDEN_PROBLEM_JSON)))
        .authorizeHttpRequests(auth -> {
          auth.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll();
          auth.requestMatchers("/actuator/health", "/actuator/health/**").permitAll();
          if (isDev) {
            auth.requestMatchers(HttpMethod.GET, "/v1/slots/info").permitAll();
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
          auth.requestMatchers("/v1/slots/**").hasRole("PLAYER");
          auth.anyRequest().authenticated();
        })
        .build();
  }

  private static void writeProblem(HttpServletResponse response, HttpStatus status, String body)
      throws IOException {
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    response.getWriter().write(body);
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
