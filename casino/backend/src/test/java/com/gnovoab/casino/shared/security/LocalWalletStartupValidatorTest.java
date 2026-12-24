package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.shared.security.InternalSecurityProperties.ClientConfig;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

@DisplayName("local-wallet Startup Validator Unit Tests (board #458 local-only fail-closed)")
class LocalWalletStartupValidatorTest {

  /** Mutable description of a valid configuration; each test breaks one thing. */
  private static final class Config {
    private boolean enabled = true;
    private boolean requireClients = true;
    private int ttl = 60;
    private int skew = 30;
    private int body = 8192;
    private double bulkhead = 0.60;
    private int wagerRate = 600;
    private int payoutRate = 600;
    private int lookupRate = 600;
    private int refundRate = 600;
    private final Map<String, ClientConfig> clients = new LinkedHashMap<>();
    private boolean noClients;

    Config() {
      clients.put("slot-engine", slot().build());
      clients.put("virtual-football", football().build());
    }

    InternalSecurityProperties build() {
      return new InternalSecurityProperties(
          enabled,
          "casino-wallet-internal",
          ttl,
          skew,
          requireClients,
          wagerRate,
          payoutRate,
          lookupRate,
          refundRate,
          body,
          bulkhead,
          noClients ? null : clients);
    }
  }

  private static final class Client {
    private boolean enabled = true;
    private Map<String, String> keys;
    private Set<String> games;
    private @Nullable Set<String> operations;
    private @Nullable BigDecimal maxWager;
    private @Nullable BigDecimal maxPayout;

    Client(String kid, String game, Set<String> operations, String wager, String payout) {
      this.keys = Map.of(kid, "pem");
      this.games = Set.of(game);
      this.operations = operations;
      this.maxWager = new BigDecimal(wager);
      this.maxPayout = new BigDecimal(payout);
    }

    ClientConfig build() {
      return new ClientConfig(
          enabled, keys, games, maxWager, maxPayout, operations, null, null, null, null);
    }
  }

  private static Client slot() {
    return new Client(
        "slot-engine-2026-01",
        "classic-3reel",
        Set.of("wagers", "payouts", "ledger-entries"),
        "1000.00",
        "250000.00");
  }

  private static Client football() {
    return new Client(
        "virtual-football-2026-01",
        "virtual-football",
        InternalSecurityProperties.OPERATIONS,
        "10000.00",
        "1000000.00");
  }

  private static void validate(Config config, String... profiles) {
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles(profiles);
    new LocalWalletStartupValidator(environment, config.build()).validate();
  }

  private static void assertRejected(Consumer<Config> breakIt, String message) {
    Config config = new Config();
    breakIt.accept(config);
    assertThatThrownBy(() -> validate(config, "preview", "local-wallet"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("local-wallet: ")
        .hasMessageContaining(message);
  }

  private static void assertSlotRejected(Consumer<Client> breakIt, String message) {
    assertRejected(
        config -> {
          Client client = slot();
          breakIt.accept(client);
          config.clients.put("slot-engine", client.build());
        },
        message);
  }

  @Test
  @DisplayName("Valid configuration passes, including one client only and lower caps")
  void acceptsValidConfiguration() {
    assertThatCode(() -> validate(new Config(), "preview", "local-wallet"))
        .doesNotThrowAnyException();

    Config footballOnly = new Config();
    Client disabled = slot();
    disabled.enabled = false;
    disabled.keys = Map.of();
    footballOnly.clients.put("slot-engine", disabled.build());
    Client lower = football();
    lower.maxWager = BigDecimal.ONE;
    lower.maxPayout = BigDecimal.TEN;
    lower.operations = Set.of("wagers");
    footballOnly.clients.put("virtual-football", lower.build());
    assertThatCode(() -> validate(footballOnly, "preview", "local-wallet"))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("Without the local-wallet profile the guard does nothing")
  void ignoresOtherProfiles() {
    Config config = new Config();
    config.enabled = false;
    assertThatCode(() -> validate(config, "preview")).doesNotThrowAnyException();
    assertThatCode(() -> validate(config, "uat")).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "local-wallet",
        "dev,local-wallet",
        "preview,local-wallet,dev",
        "uat,local-wallet",
        "preview,local-wallet,uat",
        "preview,local-wallet,prod"
      })
  @DisplayName("Any profile set other than preview,local-wallet fails closed")
  void rejectsOtherProfileSets(String profiles) {
    assertThatThrownBy(() -> validate(new Config(), profiles.split(",")))
        .hasMessageContaining("exactly the profiles preview,local-wallet");
  }

  @Test
  @DisplayName("Global settings looser than the committed limits fail closed")
  void rejectsLoosenedGlobals() {
    assertRejected(c -> c.enabled = false, "enabled must be true");
    assertRejected(c -> c.requireClients = false, "require-configured-clients");
    assertRejected(c -> c.ttl = 61, "max-token-ttl-seconds");
    assertRejected(c -> c.skew = 31, "clock-skew-seconds");
    assertRejected(c -> c.body = 8193, "max-body-bytes");
    assertRejected(c -> c.bulkhead = 0.61, "bulkhead-max-pool-ratio");
    assertRejected(c -> c.wagerRate = 601, "global rate limits");
    assertRejected(c -> c.payoutRate = 601, "global rate limits");
    assertRejected(c -> c.lookupRate = 601, "global rate limits");
    assertRejected(c -> c.refundRate = 601, "global rate limits");
  }

  @Test
  @DisplayName("Missing, unknown, or all-disabled clients fail closed")
  void rejectsBadClientSet() {
    assertRejected(c -> c.noClients = true, "clients must be configured");
    assertRejected(c -> c.clients.put("other-game", slot().build()), "unknown client");
    assertRejected(
        c -> {
          Client slot = slot();
          slot.enabled = false;
          Client football = football();
          football.enabled = false;
          c.clients.put("slot-engine", slot.build());
          c.clients.put("virtual-football", football.build());
        },
        "at least one client");
  }

  @Test
  @DisplayName("An enabled client must match its contract exactly and explicitly")
  void rejectsClientOutsideContract() {
    assertSlotRejected(c -> c.keys = Map.of(), "keys must hold");
    assertSlotRejected(c -> c.keys = Map.of("slot-engine-2026-01", " "), "keys must hold");
    assertSlotRejected(c -> c.keys = Map.of("other-kid", "pem"), "keys must hold");
    assertSlotRejected(
        c -> c.keys = Map.of("slot-engine-2026-01", "pem", "other-kid", "pem"), "keys must hold");
    assertSlotRejected(c -> c.games = Set.of("virtual-football"), "allowed-game-ids");
    assertSlotRejected(c -> c.operations = null, "allowed-operations");
    assertSlotRejected(c -> c.operations = Set.of("wagers", "refunds"), "allowed-operations");
    assertSlotRejected(c -> c.maxWager = null, "max-wager-amount");
    assertSlotRejected(c -> c.maxWager = new BigDecimal("1000.01"), "max-wager-amount");
    assertSlotRejected(c -> c.maxPayout = null, "max-payout-amount");
    assertSlotRejected(c -> c.maxPayout = new BigDecimal("250000.01"), "max-payout-amount");
  }
}
