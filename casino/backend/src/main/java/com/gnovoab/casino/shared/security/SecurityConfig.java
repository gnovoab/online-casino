package com.gnovoab.casino.shared.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
public class SecurityConfig {

  @Bean
  public PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder();
  }

  @Bean
  public SecurityFilterChain securityFilterChain(
      HttpSecurity http, Environment env, JwtAuthenticationFilter jwtAuthenticationFilter)
      throws Exception {
    boolean isDev = env.acceptsProfiles(Profiles.of("dev"));
    return http.csrf(AbstractHttpConfigurer::disable)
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
                  "/v1/lobby/games", "/v1/auth/register", "/v1/auth/login", "/v1/auth/refresh")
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
        .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
        .build();
  }
}
