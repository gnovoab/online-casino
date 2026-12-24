package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.KeyPair;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

@DisplayName("Internal services config binding (two-client staged UAT profile; boards #440/#451)")
class UatInternalServicesConfigBindingTest {

  private static final KeyPair SLOT_KEY = ServiceJwtTestSupport.generateKeyPair();
  private static final String SLOT_PEM = ServiceJwtTestSupport.publicPem(SLOT_KEY);
  private static final KeyPair FOOTBALL_KEY = ServiceJwtTestSupport.generateKeyPair();
  private static final String FOOTBALL_PEM = ServiceJwtTestSupport.publicPem(FOOTBALL_KEY);

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withInitializer(new ConfigDataApplicationContextInitializer())
          .withUserConfiguration(PropertiesConfig.class);

  @EnableConfigurationProperties(InternalSecurityProperties.class)
  static class PropertiesConfig {}

  private static InternalSecurityProperties.ClientConfig client(
      InternalSecurityProperties properties, String serviceId) {
    Map<String, InternalSecurityProperties.ClientConfig> clients = properties.clients();
    assertThat(clients).as("clients bound").isNotNull();
    return Objects.requireNonNull(Objects.requireNonNull(clients).get(serviceId));
  }

  @Test
  @DisplayName("base profile keeps slot-engine enabled by default and virtual-football disabled")
  void baseProfileBinding() {
    runner.run(context -> {
      assertThat(context).hasNotFailed();
      InternalSecurityProperties properties = context.getBean(InternalSecurityProperties.class);
      assertThat(properties.enabled()).isTrue();
      assertThat(properties.clients()).containsOnlyKeys("slot-engine", "virtual-football");
      assertThat(client(properties, "slot-engine").enabled()).isTrue();
      assertThat(client(properties, "virtual-football").enabled()).isFalse();
      assertThat(properties.allAllowedGameIds()).containsOnly("classic-3reel");
    });
  }

  @Test
  @DisplayName("an omitted client enabled flag defaults to true")
  void omittedEnabledDefaultsTrue() {
    runner
        .withPropertyValues(
            "casino.security.internal-services.clients.custom.keys.custom-2026-01=" + SLOT_PEM,
            "casino.security.internal-services.clients.custom.allowed-game-ids[0]=custom-game")
        .run(context -> {
          assertThat(context).hasNotFailed();
          InternalSecurityProperties properties = context.getBean(InternalSecurityProperties.class);
          assertThat(client(properties, "custom").enabled()).isTrue();
        });
  }

  @Test
  @DisplayName("merged application-uat.yml stays wallet-off with both clients explicitly disabled")
  void uatProfileStagedWalletOffBinding() {
    runner
        .withPropertyValues(
            "spring.profiles.active=uat",
            "SLOT_ENGINE_PUBLIC_KEY_PEM=" + SLOT_PEM,
            "VIRTUAL_FOOTBALL_PUBLIC_KEY_PEM=" + FOOTBALL_PEM)
        .run(context -> {
          assertThat(context).hasNotFailed();
          InternalSecurityProperties properties = context.getBean(InternalSecurityProperties.class);
          assertThat(properties.enabled()).isFalse();
          assertThat(properties.audience()).isEqualTo("casino-wallet-internal");
          assertThat(properties.requireConfiguredClients()).isTrue();
          assertThat(properties.maxTokenTtlSeconds()).isEqualTo(60);
          assertThat(properties.clockSkewSeconds()).isEqualTo(30);
          assertThat(properties.wagerRateLimitPerMinute()).isEqualTo(600);
          assertThat(properties.payoutRateLimitPerMinute()).isEqualTo(600);
          assertThat(properties.lookupRateLimitPerMinute()).isEqualTo(600);
          assertThat(properties.refundRateLimitPerMinute()).isEqualTo(600);
          assertThat(properties.maxBodyBytes()).isEqualTo(8192);
          assertThat(properties.bulkheadMaxPoolRatio()).isEqualTo(0.60);
          assertThat(properties.clients()).containsOnlyKeys("slot-engine", "virtual-football");
          InternalSecurityProperties.ClientConfig slot = client(properties, "slot-engine");
          InternalSecurityProperties.ClientConfig football = client(properties, "virtual-football");
          assertThat(slot.enabled()).isFalse();
          assertThat(football.enabled()).isFalse();
          assertThat(slot.keys()).containsKey("slot-engine-2026-01");
          assertThat(slot.keys().get("slot-engine-2026-01")).contains("BEGIN PUBLIC KEY");
          assertThat(slot.allowedGameIds()).containsExactly("classic-3reel");
          assertThat(slot.allowedOperations())
              .containsExactlyInAnyOrder("wagers", "payouts", "ledger-entries");
          assertThat(slot.configuredMaxWagerAmount()).isEqualByComparingTo("1000.00");
          assertThat(slot.configuredMaxPayoutAmount()).isEqualByComparingTo("250000.00");
          assertThat(slot.wagerRateLimitPerMinute()).isEqualTo(60);
          assertThat(slot.payoutRateLimitPerMinute()).isEqualTo(60);
          assertThat(slot.lookupRateLimitPerMinute()).isEqualTo(60);
          assertThat(slot.refundRateLimitPerMinute()).isEqualTo(60);
          assertThat(football.keys()).containsKey("virtual-football-2026-01");
          assertThat(football.keys().get("virtual-football-2026-01")).contains("BEGIN PUBLIC KEY");
          assertThat(football.allowedGameIds()).containsExactly("virtual-football");
          assertThat(football.allowedOperations())
              .containsExactlyInAnyOrder("wagers", "payouts", "refunds", "ledger-entries");
          assertThat(football.configuredMaxWagerAmount()).isEqualByComparingTo("10000.00");
          assertThat(football.configuredMaxPayoutAmount()).isEqualByComparingTo("1000000.00");
          assertThat(football.wagerRateLimitPerMinute()).isEqualTo(120);
          assertThat(football.payoutRateLimitPerMinute()).isEqualTo(120);
          assertThat(football.lookupRateLimitPerMinute()).isEqualTo(120);
          assertThat(football.refundRateLimitPerMinute()).isEqualTo(120);
          assertThat(properties.allAllowedGameIds()).isEmpty();
        });
  }

  @Test
  @DisplayName("deployment overrides can enable global internal services and both clients")
  void uatProfileBothClientsEnabledBinding() {
    runner
        .withPropertyValues(
            "spring.profiles.active=uat",
            "SLOT_ENGINE_PUBLIC_KEY_PEM=" + SLOT_PEM,
            "VIRTUAL_FOOTBALL_PUBLIC_KEY_PEM=" + FOOTBALL_PEM,
            "casino.security.internal-services.enabled=true",
            "casino.security.internal-services.clients.slot-engine.enabled=true",
            "casino.security.internal-services.clients.virtual-football.enabled=true")
        .run(context -> {
          assertThat(context).hasNotFailed();
          InternalSecurityProperties properties = context.getBean(InternalSecurityProperties.class);
          assertThat(properties.enabled()).isTrue();
          assertThat(client(properties, "slot-engine").enabled()).isTrue();
          assertThat(client(properties, "virtual-football").enabled()).isTrue();
          assertThat(properties.allAllowedGameIds())
              .containsExactlyInAnyOrder("classic-3reel", "virtual-football");
        });
  }

  @Test
  @DisplayName("deployment overrides can enable football only while slot-engine stays disabled")
  void uatProfileFootballOnlyBinding() {
    runner
        .withPropertyValues(
            "spring.profiles.active=uat",
            "SLOT_ENGINE_PUBLIC_KEY_PEM=" + SLOT_PEM,
            "VIRTUAL_FOOTBALL_PUBLIC_KEY_PEM=" + FOOTBALL_PEM,
            "casino.security.internal-services.enabled=true",
            "casino.security.internal-services.clients.virtual-football.enabled=true")
        .run(context -> {
          assertThat(context).hasNotFailed();
          InternalSecurityProperties properties = context.getBean(InternalSecurityProperties.class);
          assertThat(properties.enabled()).isTrue();
          assertThat(client(properties, "slot-engine").enabled()).isFalse();
          assertThat(client(properties, "virtual-football").enabled()).isTrue();
          assertThat(properties.allAllowedGameIds()).containsExactly("virtual-football");
        });
  }
}
