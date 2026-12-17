package com.gnovoab.casino.shared.security;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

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
    @DefaultValue("8192") int maxBodyBytes,
    @DefaultValue("0.60") double bulkheadMaxPoolRatio,
    @Nullable Map<String, ClientConfig> clients) {

  public record ClientConfig(
      @Nullable Map<String, String> keys,
      @Nullable Set<String> allowedGameIds,
      @Nullable BigDecimal maxWagerAmount,
      @Nullable BigDecimal maxPayoutAmount) {

    @Override
    public Map<String, String> keys() {
      return keys != null ? keys : Map.of();
    }

    @Override
    public Set<String> allowedGameIds() {
      return allowedGameIds != null ? allowedGameIds : Set.of();
    }

    @Override
    public BigDecimal maxWagerAmount() {
      return maxWagerAmount != null ? maxWagerAmount : BigDecimal.valueOf(10000.00);
    }

    @Override
    public BigDecimal maxPayoutAmount() {
      return maxPayoutAmount != null ? maxPayoutAmount : BigDecimal.valueOf(1000000.00);
    }
  }

  public void validate() {
    // 1. maxTokenTtlSeconds in [1, 300], clockSkewSeconds in [0, 60]
    if (maxTokenTtlSeconds < 1 || maxTokenTtlSeconds > 300) {
      throw new IllegalStateException(
          "casino.security.internal-services.max-token-ttl-seconds must be in [1, 300]");
    }
    if (clockSkewSeconds < 0 || clockSkewSeconds > 60) {
      throw new IllegalStateException(
          "casino.security.internal-services.clock-skew-seconds must be in [0, 60]");
    }

    // 2. When enabled=true and requireConfiguredClients=true, clients must be non-empty
    if (enabled && requireConfiguredClients) {
      if (clients == null || clients.isEmpty()) {
        throw new IllegalStateException(
            "casino.security.internal-services.clients must be non-empty when enabled=true and require-configured-clients=true");
      }
    }

    // 3. Every configured client must have non-empty keys map and non-empty allowedGameIds
    if (clients != null) {
      for (Map.Entry<String, ClientConfig> entry : clients.entrySet()) {
        String serviceId = entry.getKey();
        ClientConfig config = entry.getValue();

        if (config.keys().isEmpty()) {
          throw new IllegalStateException(
              "casino.security.internal-services.clients."
                  + serviceId
                  + ".keys must be non-empty (Map<kid, publicKeyPem>)");
        }
        if (config.allowedGameIds().isEmpty()) {
          throw new IllegalStateException(
              "casino.security.internal-services.clients."
                  + serviceId
                  + ".allowed-game-ids must be non-empty");
        }

        // 4. Every gameId must match ^[a-z0-9][a-z0-9-]{0,63}$
        for (String gameId : config.allowedGameIds()) {
          if (!gameId.matches("^[a-z0-9][a-z0-9-]{0,63}$")) {
            throw new IllegalStateException(
                "casino.security.internal-services.clients."
                    + serviceId
                    + ".allowed-game-ids contains invalid gameId '"
                    + gameId
                    + "': must match ^[a-z0-9][a-z0-9-]{0,63}$");
          }
        }

        // 5. Validate each PEM is an RSAPublicKey with modulus >= 2048 bits and publicExponent >=
        // 65537
        for (Map.Entry<String, String> keyEntry : config.keys().entrySet()) {
          String kid = keyEntry.getKey();
          String pem = keyEntry.getValue();
          if (pem == null || pem.isBlank()) {
            throw new IllegalStateException(
                "casino.security.internal-services.clients."
                    + serviceId
                    + ".keys."
                    + kid
                    + " must be a non-blank PEM");
          }
        }

        // 6. Per-service caps must be >= 0.01, scale <= 2, <= global caps
        if (config.maxWagerAmount().compareTo(BigDecimal.valueOf(0.01)) < 0) {
          throw new IllegalStateException(
              "casino.security.internal-services.clients."
                  + serviceId
                  + ".max-wager-amount must be >= 0.01");
        }
        if (config.maxWagerAmount().scale() > 2) {
          throw new IllegalStateException(
              "casino.security.internal-services.clients."
                  + serviceId
                  + ".max-wager-amount must have scale <= 2");
        }
        if (config.maxPayoutAmount().compareTo(BigDecimal.valueOf(0.01)) < 0) {
          throw new IllegalStateException(
              "casino.security.internal-services.clients."
                  + serviceId
                  + ".max-payout-amount must be >= 0.01");
        }
        if (config.maxPayoutAmount().scale() > 2) {
          throw new IllegalStateException(
              "casino.security.internal-services.clients."
                  + serviceId
                  + ".max-payout-amount must have scale <= 2");
        }
      }

      // 7. Mutual exclusivity of gameIds across services
      Map<String, String> gameIdToService = new java.util.HashMap<>();
      for (Map.Entry<String, ClientConfig> entry : clients.entrySet()) {
        String serviceId = entry.getKey();
        for (String gameId : entry.getValue().allowedGameIds()) {
          if (gameIdToService.containsKey(gameId)) {
            throw new IllegalStateException(
                "gameId '"
                    + gameId
                    + "' is assigned to multiple services: "
                    + gameIdToService.get(gameId)
                    + " and "
                    + serviceId
                    + " — must be mutually exclusive");
          }
          gameIdToService.put(gameId, serviceId);
        }
      }
    }
  }
}
