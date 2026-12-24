package com.gnovoab.casino.shared.security;

import com.gnovoab.casino.shared.security.InternalSecurityProperties.ClientConfig;
import jakarta.annotation.PostConstruct;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * Fail-closed startup guard for the local-only {@code local-wallet} opt-in (board #458). Loopback
 * rules come from {@link PreviewStartupValidator}: this guard requires the preview profile, so they
 * always apply. Messages name properties, never values.
 */
@Component
public class LocalWalletStartupValidator {

  private record Contract(
      String kid,
      String gameId,
      Set<String> operations,
      BigDecimal maxWager,
      BigDecimal maxPayout) {}

  private static final Map<String, Contract> CONTRACTS =
      Map.of(
          "slot-engine",
          new Contract(
              "slot-engine-2026-01",
              "classic-3reel",
              Set.of("wagers", "payouts", "ledger-entries"),
              new BigDecimal("1000.00"),
              new BigDecimal("250000.00")),
          "virtual-football",
          new Contract(
              "virtual-football-2026-01",
              "virtual-football",
              InternalSecurityProperties.OPERATIONS,
              new BigDecimal("10000.00"),
              new BigDecimal("1000000.00")));

  private final Environment environment;
  private final InternalSecurityProperties properties;

  public LocalWalletStartupValidator(
      Environment environment, InternalSecurityProperties properties) {
    this.environment = environment;
    this.properties = properties;
  }

  @PostConstruct
  public void validate() {
    if (!environment.acceptsProfiles(Profiles.of("local-wallet"))) {
      return;
    }
    check(
        Set.of(environment.getActiveProfiles()).equals(Set.of("preview", "local-wallet")),
        "local-wallet requires exactly the profiles preview,local-wallet");
    // Also catches local-wallet,preview: preview would then win and leave the API disabled.
    check(properties.enabled(), "internal-services.enabled must be true (order preview first)");
    check(properties.requireConfiguredClients(), "require-configured-clients=true required");
    check(properties.maxTokenTtlSeconds() <= 60, "max-token-ttl-seconds must be <= 60");
    check(properties.clockSkewSeconds() <= 30, "clock-skew-seconds must be <= 30");
    check(properties.maxBodyBytes() <= 8192, "max-body-bytes must be <= 8192");
    check(properties.bulkheadMaxPoolRatio() <= 0.60, "bulkhead-max-pool-ratio must be <= 0.60");
    check(
        properties.wagerRateLimitPerMinute() <= 600
            && properties.payoutRateLimitPerMinute() <= 600
            && properties.lookupRateLimitPerMinute() <= 600
            && properties.refundRateLimitPerMinute() <= 600,
        "global rate limits must be <= 600 per minute");

    Map<String, ClientConfig> clients = properties.clients();
    check(clients != null, "clients must be configured");
    if (clients == null) {
      return;
    }
    check(CONTRACTS.keySet().containsAll(clients.keySet()), "clients contains an unknown client");
    check(
        clients.values().stream().anyMatch(ClientConfig::enabled),
        "at least one client must be enabled");
    clients.forEach(LocalWalletStartupValidator::checkClient);
  }

  private static void checkClient(String serviceId, ClientConfig client) {
    Contract contract = CONTRACTS.get(serviceId);
    if (contract == null || !client.enabled()) {
      return;
    }
    String prefix = "clients." + serviceId + ".";
    String key = client.keys().get(contract.kid());
    check(
        client.keys().size() == 1 && key != null && !key.isBlank(),
        prefix + "keys must hold exactly the expected kid with a public key");
    check(
        client.allowedGameIds().equals(Set.of(contract.gameId())),
        prefix + "allowed-game-ids differs from the client contract");
    Set<String> operations = client.allowedOperations();
    check(
        operations != null && contract.operations().containsAll(operations),
        prefix + "allowed-operations must be explicit and within the client contract");
    check(
        within(client.maxWagerAmount(), contract.maxWager()),
        prefix + "max-wager-amount must be explicit and within the client contract");
    check(
        within(client.maxPayoutAmount(), contract.maxPayout()),
        prefix + "max-payout-amount must be explicit and within the client contract");
  }

  private static boolean within(@Nullable BigDecimal value, BigDecimal ceiling) {
    return value != null && value.compareTo(ceiling) <= 0;
  }

  private static void check(boolean condition, String message) {
    if (!condition) {
      throw new IllegalStateException("local-wallet: " + message);
    }
  }
}
