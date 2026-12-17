package com.gnovoab.virtualsports.football.sportsbook.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Player JWT verification and cached JWKS configuration. */
@ConfigurationProperties("football.auth")
public record AuthProperties(
    @DefaultValue("http://localhost:8080/.well-known/jwks.json") URI jwksUri,
    @DefaultValue("https://casino.gnovoab.com") String issuer,
    @DefaultValue("casino-api") String audience,
    @DefaultValue("1s") Duration connectTimeout,
    @DefaultValue("2s") Duration readTimeout,
    @DefaultValue("300s") Duration jwksMaxAge,
    @DefaultValue("30s") Duration unknownKidRefreshInterval,
    @DefaultValue("4096") int maxTokenBytes,
    @DefaultValue("0s") Duration clockSkew) {

  public AuthProperties {
    if (jwksUri == null || !jwksUri.isAbsolute()) {
      throw new IllegalArgumentException("football.auth.jwks-uri must be an absolute URI");
    }
    if (issuer == null || issuer.isBlank()) {
      throw new IllegalArgumentException("football.auth.issuer must not be blank");
    }
    if (audience == null || audience.isBlank()) {
      throw new IllegalArgumentException("football.auth.audience must not be blank");
    }
    requirePositive(connectTimeout, "football.auth.connect-timeout");
    requirePositive(readTimeout, "football.auth.read-timeout");
    requirePositive(jwksMaxAge, "football.auth.jwks-max-age");
    requirePositive(unknownKidRefreshInterval, "football.auth.unknown-kid-refresh-interval");
    if (maxTokenBytes < 256 || maxTokenBytes > 65536) {
      throw new IllegalArgumentException("football.auth.max-token-bytes is out of range");
    }
    if (clockSkew == null || clockSkew.isNegative()) {
      throw new IllegalArgumentException("football.auth.clock-skew must not be negative");
    }
  }

  private static void requirePositive(Duration value, String name) {
    if (value == null || value.isZero() || value.isNegative()) {
      throw new IllegalArgumentException(name + " must be positive");
    }
  }
}
