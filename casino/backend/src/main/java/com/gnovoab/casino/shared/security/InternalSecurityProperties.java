package com.gnovoab.casino.shared.security;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Internal service-to-service authentication configuration (ADR-006 D1). All security invariants
 * are validated fail-fast at startup via {@link #validate(BigInteger, BigDecimal, BigDecimal)}.
 */
@ConfigurationProperties(prefix = "casino.security.internal-services")
@Validated
public record InternalSecurityProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("casino-wallet-internal") String audience,
    @DefaultValue("300") int maxTokenTtlSeconds,
    @DefaultValue("30") int clockSkewSeconds,
    @DefaultValue("true") boolean requireConfiguredClients,
    @DefaultValue("600") int wagerRateLimitPerMinute,
    @DefaultValue("600") int payoutRateLimitPerMinute,
    @DefaultValue("600") int lookupRateLimitPerMinute,
    @DefaultValue("600") int refundRateLimitPerMinute,
    @DefaultValue("8192") int maxBodyBytes,
    @DefaultValue("0.60") double bulkheadMaxPoolRatio,
    @Nullable Map<String, ClientConfig> clients) {

  public static final String GAME_ID_PATTERN = "^[a-z0-9][a-z0-9-]{0,63}$";
  private static final Pattern GAME_ID_REGEX = Pattern.compile(GAME_ID_PATTERN);
  private static final BigDecimal MIN_AMOUNT = new BigDecimal("0.01");

  public record ClientConfig(
      @Nullable Map<String, String> keys,
      @Nullable Set<String> allowedGameIds,
      @Nullable BigDecimal maxWagerAmount,
      @Nullable BigDecimal maxPayoutAmount) {

    public Map<String, String> keys() {
      return keys != null ? Map.copyOf(keys) : Map.of();
    }

    public Set<String> allowedGameIds() {
      return allowedGameIds != null ? Set.copyOf(allowedGameIds) : Set.of();
    }

    public @Nullable BigDecimal configuredMaxWagerAmount() {
      return maxWagerAmount;
    }

    public @Nullable BigDecimal configuredMaxPayoutAmount() {
      return maxPayoutAmount;
    }
  }

  public void validate(
      BigInteger playerPublicKeyModulus, BigDecimal globalMaxWager, BigDecimal globalMaxPayout) {
    if (maxTokenTtlSeconds < 1 || maxTokenTtlSeconds > 300) {
      throw new IllegalStateException(
          "casino.security.internal-services.max-token-ttl-seconds must be in [1, 300]");
    }
    if (audience == null
        || audience.isBlank()
        || !audience.equals(audience.trim())
        || "casino-api".equals(audience)) {
      throw new IllegalStateException(
          "casino.security.internal-services.audience must be non-blank and distinct from player audience 'casino-api'");
    }
    if (clockSkewSeconds < 0 || clockSkewSeconds > 60) {
      throw new IllegalStateException(
          "casino.security.internal-services.clock-skew-seconds must be in [0, 60]");
    }
    if (maxBodyBytes <= 0) {
      throw new IllegalStateException(
          "casino.security.internal-services.max-body-bytes must be positive");
    }
    if (bulkheadMaxPoolRatio <= 0 || bulkheadMaxPoolRatio > 1) {
      throw new IllegalStateException(
          "casino.security.internal-services.bulkhead-max-pool-ratio must be in (0, 1]");
    }
    if (wagerRateLimitPerMinute <= 0
        || payoutRateLimitPerMinute <= 0
        || lookupRateLimitPerMinute <= 0
        || refundRateLimitPerMinute <= 0) {
      throw new IllegalStateException(
          "casino.security.internal-services rate limits must be positive");
    }
    if (enabled && requireConfiguredClients && (clients == null || clients.isEmpty())) {
      throw new IllegalStateException(
          "casino.security.internal-services.clients must be non-empty when enabled=true and require-configured-clients=true");
    }
    if (!enabled) {
      // Disabled internal services deny every /v1/internal/** request (denyAll). Client key
      // material is never used, so profiles that intentionally disable the internal API (for
      // example the local-only preview profile) do not need service key configuration.
      return;
    }

    Map<String, String> gameIdOwners = new HashMap<>();
    if (clients == null) {
      return;
    }
    for (Map.Entry<String, ClientConfig> entry : clients.entrySet()) {
      String serviceId = entry.getKey();
      ClientConfig config = entry.getValue();
      if (serviceId == null || serviceId.isBlank()) {
        throw new IllegalStateException("client serviceId must be non-blank");
      }
      if (config == null) {
        throw new IllegalStateException(
            "casino.security.internal-services.clients." + serviceId + " must be configured");
      }

      Map<String, String> keys = config.keys();
      if (keys.isEmpty()) {
        throw new IllegalStateException(
            "casino.security.internal-services.clients."
                + serviceId
                + ".keys must be non-empty (Map<kid, publicKeyPem>)");
      }
      Set<String> allowedGameIds = config.allowedGameIds();
      if (allowedGameIds.isEmpty()) {
        throw new IllegalStateException(
            "casino.security.internal-services.clients."
                + serviceId
                + ".allowed-game-ids must be non-empty");
      }

      for (String gameId : allowedGameIds) {
        if (gameId == null || !GAME_ID_REGEX.matcher(gameId).matches()) {
          throw new IllegalStateException(
              "casino.security.internal-services.clients."
                  + serviceId
                  + ".allowed-game-ids contains invalid gameId '"
                  + gameId
                  + "': must match "
                  + GAME_ID_PATTERN);
        }
        String previousOwner = gameIdOwners.putIfAbsent(gameId, serviceId);
        if (previousOwner != null) {
          throw new IllegalStateException(
              "gameId '"
                  + gameId
                  + "' is assigned to multiple services: "
                  + previousOwner
                  + " and "
                  + serviceId
                  + " — must be mutually exclusive");
        }
      }

      for (Map.Entry<String, String> keyEntry : keys.entrySet()) {
        String kid = keyEntry.getKey();
        if (kid == null || kid.isBlank()) {
          throw new IllegalStateException(
              "casino.security.internal-services.clients."
                  + serviceId
                  + ".keys contains a blank kid");
        }
        RSAPublicKeyKeyValidator.validate(kid, keyEntry.getValue(), playerPublicKeyModulus);
      }

      validateCap(serviceId, "max-wager-amount", config.configuredMaxWagerAmount(), globalMaxWager);
      validateCap(
          serviceId, "max-payout-amount", config.configuredMaxPayoutAmount(), globalMaxPayout);
    }
  }

  private static void validateCap(
      String serviceId, String field, @Nullable BigDecimal configured, BigDecimal globalMax) {
    if (configured == null) {
      return;
    }
    if (configured.compareTo(MIN_AMOUNT) < 0) {
      throw new IllegalStateException(
          "casino.security.internal-services.clients."
              + serviceId
              + "."
              + field
              + " must be >= 0.01");
    }
    if (configured.scale() > 2) {
      throw new IllegalStateException(
          "casino.security.internal-services.clients."
              + serviceId
              + "."
              + field
              + " must have scale <= 2");
    }
    if (globalMax != null && configured.compareTo(globalMax) > 0) {
      throw new IllegalStateException(
          "casino.security.internal-services.clients."
              + serviceId
              + "."
              + field
              + " must be <= global casino.wallet ceiling");
    }
  }

  /** Small indirection keeps RSA parsing/validation shared with the authentication filter. */
  static final class RSAPublicKeyKeyValidator {
    private RSAPublicKeyKeyValidator() {}

    static void validate(String kid, String pem, @Nullable BigInteger playerModulus) {
      var publicKey = RsaPemParser.parseServicePublicKey(kid, pem);
      if (playerModulus != null && publicKey.getModulus().equals(playerModulus)) {
        throw new IllegalStateException(
            "Configured internal service key kid="
                + kid
                + " must be distinct from casino's player JWT public key modulus");
      }
    }
  }

  public Set<String> allAllowedGameIds() {
    Set<String> all = new HashSet<>();
    if (clients != null) {
      for (ClientConfig config : clients.values()) {
        all.addAll(config.allowedGameIds());
      }
    }
    return all;
  }
}
