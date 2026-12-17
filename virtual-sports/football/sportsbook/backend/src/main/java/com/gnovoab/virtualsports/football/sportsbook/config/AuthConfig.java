package com.gnovoab.virtualsports.football.sportsbook.config;

import com.gnovoab.virtualsports.football.sportsbook.auth.PlayerJwtVerifier;
import com.gnovoab.virtualsports.football.sportsbook.auth.jwks.HttpJwksFetcher;
import com.gnovoab.virtualsports.football.sportsbook.auth.jwks.JwksCache;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Player JWT verification wiring (cached JWKS fetched over bounded HTTP). */
@Configuration
public class AuthConfig {

  @Bean
  public JwksCache jwksCache(AuthProperties properties, Clock clock) {
    return new JwksCache(HttpJwksFetcher.create(properties), clock, properties);
  }

  @Bean
  public PlayerJwtVerifier playerJwtVerifier(
      JwksCache jwksCache, AuthProperties properties, Clock clock) {
    return new PlayerJwtVerifier(jwksCache, properties, clock);
  }
}
