package com.gnovoab.casino.slot.config;

import com.gnovoab.casino.slot.walletclient.http.ServiceJwtMinter;
import com.gnovoab.casino.slot.walletclient.http.WalletEndpoint;
import com.gnovoab.casino.slot.walletclient.http.WalletResilience;
import java.time.Clock;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.env.Environment;

/**
 * Outbound casino wallet config; disabled by default, secrets redacted and validated if enabled.
 */
@ConfigurationProperties(prefix = "slot.wallet")
public class WalletProperties {

  private boolean enabled;
  private String baseUrl = "http://localhost:8080";
  private String issuer = ServiceJwtMinter.SERVICE_ISSUER;
  private String audience = ServiceJwtMinter.WALLET_AUDIENCE;
  private String signingKeyId = "slot-engine-2026-01";
  private int jwtTtlSeconds = ServiceJwtMinter.DEFAULT_TTL_SECONDS;
  private String signingPrivateKeyPem = "";
  private String signingPublicKeyPem = "";
  private int maxAttempts = WalletResilience.DEFAULT_MAX_ATTEMPTS;
  private Duration retryBaseBackoff = WalletResilience.DEFAULT_BASE_BACKOFF;
  private Duration retryMaxBackoff = WalletResilience.DEFAULT_MAX_BACKOFF;
  private int maxConcurrentCalls = 4;
  private Duration connectTimeout = Duration.ofSeconds(1);
  private Duration wagerReadTimeout = Duration.ofSeconds(3);
  private Duration payoutReadTimeout = Duration.ofSeconds(6);
  private Duration lookupReadTimeout = Duration.ofSeconds(6);

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public String getBaseUrl() {
    return baseUrl;
  }

  public void setBaseUrl(String baseUrl) {
    this.baseUrl = baseUrl;
  }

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

  public String getSigningKeyId() {
    return signingKeyId;
  }

  public void setSigningKeyId(String signingKeyId) {
    this.signingKeyId = signingKeyId;
  }

  public int getJwtTtlSeconds() {
    return jwtTtlSeconds;
  }

  public void setJwtTtlSeconds(int jwtTtlSeconds) {
    this.jwtTtlSeconds = jwtTtlSeconds;
  }

  public void setSigningPrivateKeyPem(@Nullable String signingPrivateKeyPem) {
    this.signingPrivateKeyPem = signingPrivateKeyPem == null ? "" : signingPrivateKeyPem;
  }

  public void setSigningPublicKeyPem(@Nullable String signingPublicKeyPem) {
    this.signingPublicKeyPem = signingPublicKeyPem == null ? "" : signingPublicKeyPem;
  }

  public int getMaxAttempts() {
    return maxAttempts;
  }

  public void setMaxAttempts(int maxAttempts) {
    this.maxAttempts = maxAttempts;
  }

  public Duration getRetryBaseBackoff() {
    return retryBaseBackoff;
  }

  public void setRetryBaseBackoff(Duration retryBaseBackoff) {
    this.retryBaseBackoff = retryBaseBackoff;
  }

  public Duration getRetryMaxBackoff() {
    return retryMaxBackoff;
  }

  public void setRetryMaxBackoff(Duration retryMaxBackoff) {
    this.retryMaxBackoff = retryMaxBackoff;
  }

  public int getMaxConcurrentCalls() {
    return maxConcurrentCalls;
  }

  public void setMaxConcurrentCalls(int maxConcurrentCalls) {
    this.maxConcurrentCalls = maxConcurrentCalls;
  }

  public Duration getConnectTimeout() {
    return connectTimeout;
  }

  public void setConnectTimeout(Duration connectTimeout) {
    this.connectTimeout = connectTimeout;
  }

  public Duration getWagerReadTimeout() {
    return wagerReadTimeout;
  }

  public void setWagerReadTimeout(Duration wagerReadTimeout) {
    this.wagerReadTimeout = wagerReadTimeout;
  }

  public Duration getPayoutReadTimeout() {
    return payoutReadTimeout;
  }

  public void setPayoutReadTimeout(Duration payoutReadTimeout) {
    this.payoutReadTimeout = payoutReadTimeout;
  }

  public Duration getLookupReadTimeout() {
    return lookupReadTimeout;
  }

  public void setLookupReadTimeout(Duration lookupReadTimeout) {
    this.lookupReadTimeout = lookupReadTimeout;
  }

  public WalletEndpoint endpoint(Environment environment) {
    return WalletEndpoint.of(baseUrl, environment);
  }

  public ServiceJwtMinter toServiceJwtMinter(Clock clock) {
    return new ServiceJwtMinter(
        signingKeyId,
        issuer,
        audience,
        jwtTtlSeconds,
        signingPrivateKeyPem,
        signingPublicKeyPem,
        clock);
  }

  public WalletResilience toWalletResilience(Clock clock) {
    return new WalletResilience(
        maxAttempts, retryBaseBackoff, retryMaxBackoff, maxConcurrentCalls, clock);
  }

  /**
   * Conservative upper bound for one sweeper lookup/payout HTTP call including retries: {@code
   * maxAttempts × (connectTimeout + max(payoutReadTimeout, lookupReadTimeout)) + (maxAttempts - 1)
   * × retryMaxBackoff}. With defaults this is 34s, well below the default 5m sweeper lease.
   */
  public Duration sweeperLeaseFloor() {
    Duration maxReadTimeout =
        payoutReadTimeout.compareTo(lookupReadTimeout) >= 0 ? payoutReadTimeout : lookupReadTimeout;
    Duration attemptsBudget = connectTimeout.plus(maxReadTimeout).multipliedBy(maxAttempts);
    Duration retryBudget = retryMaxBackoff.multipliedBy(Math.max(0, maxAttempts - 1));
    return attemptsBudget.plus(retryBudget);
  }

  @Override
  public String toString() {
    return "WalletProperties[enabled="
        + enabled
        + ", baseUrl="
        + baseUrl
        + ", signingKeyId="
        + signingKeyId
        + ", signingPrivateKeyPem=<redacted>, signingPublicKeyPem=<redacted>]";
  }
}
