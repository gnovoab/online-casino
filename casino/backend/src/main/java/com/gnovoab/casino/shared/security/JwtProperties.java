package com.gnovoab.casino.shared.security;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "casino.security.jwt")
public record JwtProperties(
    @Nullable String issuer,
    @Nullable String audience,
    long accessTokenTtlSeconds,
    long refreshTokenTtlDays,
    @Nullable String privateKeyPem,
    @Nullable String publicKeyPem,
    boolean allowEphemeralKeys,
    @Nullable String keyId) {

  public static final String DEFAULT_ISSUER = "https://casino.gnovoab.com";
  public static final String DEFAULT_AUDIENCE = "casino-api";

  public String effectiveIssuer() {
    return (issuer == null || issuer.isBlank()) ? DEFAULT_ISSUER : issuer;
  }

  public String effectiveAudience() {
    return (audience == null || audience.isBlank()) ? DEFAULT_AUDIENCE : audience;
  }

  public long effectiveAccessTokenTtlSeconds() {
    return accessTokenTtlSeconds > 0 ? accessTokenTtlSeconds : 900L;
  }

  public long effectiveRefreshTokenTtlDays() {
    return refreshTokenTtlDays > 0 ? refreshTokenTtlDays : 7L;
  }

  @Override
  public @Nullable String keyId() {
    return keyId;
  }
}
