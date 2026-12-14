package com.gnovoab.casino.shared.security;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
              String uri = request.getRequestURI();
              if (uri != null
                  && (uri.startsWith("/v3/api-docs") || uri.startsWith("/swagger-ui"))) {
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
          auth.requestMatchers(
                  "/v1/lobby/games",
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
}
