package com.gnovoab.casino.slot.config;

import com.gnovoab.casino.slot.shared.OutboundUrlPolicy;
import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.env.Environment;

/** Player JWKS auth configuration (pinned issuer/audience, JWKS URL, timeouts, cache bounds). */
@ConfigurationProperties(prefix = "slot.auth")
public class AuthProperties {

  private String issuer = "https://casino.gnovoab.com";
  private String audience = "casino-api";
  private String jwksUrl = "http://localhost:8080/.well-known/jwks.json";
  private long connectTimeoutMs = 1_000L;
  private long readTimeoutMs = 2_000L;
  private long cacheDefaultMaxAgeSeconds = 300L;
  private long unknownKidCooldownSeconds = 30L;
  private int maxTokenLength = 8_192;
  private boolean startupPrefetchEnabled = true;

  public String getIssuer() {
    return issuer;
  }

  public void setIssuer(String issuer) {
    this.issuer = issuer;
  }

  public String getAudience() {
    return audience;
  }

  public void setAudience(String audience) {
    this.audience = audience;
  }

  public String getJwksUrl() {
    return jwksUrl;
  }

  public void setJwksUrl(String jwksUrl) {
    this.jwksUrl = jwksUrl;
  }

  public long getConnectTimeoutMs() {
    return connectTimeoutMs;
  }

  public void setConnectTimeoutMs(long connectTimeoutMs) {
    this.connectTimeoutMs = connectTimeoutMs;
  }

  public long getReadTimeoutMs() {
    return readTimeoutMs;
  }

  public void setReadTimeoutMs(long readTimeoutMs) {
    this.readTimeoutMs = readTimeoutMs;
  }

  public long getCacheDefaultMaxAgeSeconds() {
    return cacheDefaultMaxAgeSeconds;
  }

  public void setCacheDefaultMaxAgeSeconds(long cacheDefaultMaxAgeSeconds) {
    this.cacheDefaultMaxAgeSeconds = cacheDefaultMaxAgeSeconds;
  }

  public long getUnknownKidCooldownSeconds() {
    return unknownKidCooldownSeconds;
  }

  public void setUnknownKidCooldownSeconds(long unknownKidCooldownSeconds) {
    this.unknownKidCooldownSeconds = unknownKidCooldownSeconds;
  }

  public int getMaxTokenLength() {
    return maxTokenLength;
  }

  public void setMaxTokenLength(int maxTokenLength) {
    this.maxTokenLength = maxTokenLength;
  }

  public boolean isStartupPrefetchEnabled() {
    return startupPrefetchEnabled;
  }

  public void setStartupPrefetchEnabled(boolean startupPrefetchEnabled) {
    this.startupPrefetchEnabled = startupPrefetchEnabled;
  }

  /** The JWKS URL, subject to the same HTTPS/loopback policy as the wallet base URL. */
  public URI jwksUri(Environment environment) {
    return OutboundUrlPolicy.require("slot.auth.jwks-url", jwksUrl, environment);
  }

  public void validate(Environment environment) {
    if (issuer == null || issuer.isBlank()) {
      throw new IllegalStateException("slot.auth.issuer must not be blank");
    }
    if (audience == null || audience.isBlank()) {
      throw new IllegalStateException("slot.auth.audience must not be blank");
    }
    if (connectTimeoutMs <= 0 || readTimeoutMs <= 0) {
      throw new IllegalStateException("slot.auth JWKS timeouts must be positive");
    }
    if (cacheDefaultMaxAgeSeconds <= 0 || unknownKidCooldownSeconds <= 0) {
      throw new IllegalStateException("slot.auth JWKS cache bounds must be positive");
    }
    if (maxTokenLength <= 0) {
      throw new IllegalStateException("slot.auth.max-token-length must be positive");
    }
    jwksUri(environment);
  }
}
