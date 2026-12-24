package com.gnovoab.casino.slot.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.round.sweeper.SweeperProperties;
import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.shared.TracePropagation;
import com.gnovoab.casino.slot.testsupport.RsaTestSupport;
import com.gnovoab.casino.slot.walletclient.LookupOutcome;
import com.gnovoab.casino.slot.walletclient.UnconfiguredWalletPort;
import com.gnovoab.casino.slot.walletclient.WagerLookupCommand;
import com.gnovoab.casino.slot.walletclient.WalletPort;
import com.gnovoab.casino.slot.walletclient.http.CasinoWalletClient;
import com.gnovoab.casino.slot.walletclient.http.ServiceJwtMinter;
import com.gnovoab.casino.slot.walletclient.http.WalletResilience;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.env.MockEnvironment;

@DisplayName("WalletConfig — disabled fallback, fail-fast activation guard, and composition")
class WalletConfigTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-18T10:00:00Z"), ZoneOffset.UTC);

  @Configuration
  public static class Dependencies {
    @Bean
    Clock clock() {
      return CLOCK;
    }

    @Bean
    TracePropagation tracePropagation() {
      return Map::of;
    }

    @Bean
    SlotMetrics slotMetrics() {
      return new SlotMetrics(new SimpleMeterRegistry());
    }
  }

  private static String privatePem() {
    byte[] der = RsaTestSupport.sharedKeyPair().getPrivate().getEncoded();
    String body = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der);
    return "-----"
        + "BEGIN "
        + "PRIVATE KEY"
        + "-----\n"
        + body
        + "\n-----"
        + "END "
        + "PRIVATE KEY"
        + "-----";
  }

  private static Throwable rootCause(Throwable throwable) {
    Throwable current = throwable;
    while (current.getCause() != null) {
      current = current.getCause();
    }
    return current;
  }

  private static AnnotationConfigApplicationContext contextWith(
      Map<String, Object> properties, String... activeProfiles) {
    AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    context
        .getEnvironment()
        .getPropertySources()
        .addFirst(new MapPropertySource("test", properties));
    context.getEnvironment().setActiveProfiles(activeProfiles);
    context.register(WalletConfig.class, Dependencies.class);
    return context;
  }

  @Test
  @DisplayName("Disabled default needs no secrets and creates no wallet client beans")
  void disabledModeNeedsNoSecrets() {
    try (AnnotationConfigApplicationContext context =
        contextWith(Map.of("slot.wallet.enabled", "false"))) {
      context.refresh();
      assertThat(context.getBeansOfType(ServiceJwtMinter.class)).isEmpty();
      assertThat(context.getBeansOfType(WalletResilience.class)).isEmpty();
      assertThat(context.getBeansOfType(WalletPort.class)).isEmpty();
      WalletProperties properties = context.getBean(WalletProperties.class);
      assertThat(properties.isEnabled()).isFalse();
    }
    assertThat(new RoundConfig().walletPort()).isInstanceOf(UnconfiguredWalletPort.class);
  }

  @Test
  @DisplayName("Symmetric guard rejects wallet.enabled=true with sweeper disabled in all profiles")
  void walletEnabledWithoutSweeperFailsFast() {
    for (String profile : new String[] {"dev", "prod"}) {
      assertThatThrownBy(
              () -> {
                try (AnnotationConfigApplicationContext context =
                    contextWith(
                        Map.of(
                            "slot.wallet.enabled", "true",
                            "slot.wallet.base-url", "https://casino.example:8443",
                            "slot.wallet.signing-private-key-pem", privatePem()),
                        profile)) {
                  context.refresh();
                }
              })
          .satisfies(ex ->
              assertThat(rootCause(ex))
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessageContaining(WalletConfig.ACTIVATION_MISMATCH_MESSAGE));
    }
  }

  @Test
  @DisplayName("Symmetric guard rejects sweeper.enabled=true with wallet disabled")
  void sweeperEnabledWithoutWalletFailsFast() {
    assertThatThrownBy(
            () -> {
              try (AnnotationConfigApplicationContext context =
                  contextWith(
                      Map.of("slot.sweeper.enabled", "true", "slot.wallet.enabled", "false"))) {
                context.refresh();
              }
            })
        .satisfies(ex ->
            assertThat(rootCause(ex))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(WalletConfig.ACTIVATION_MISMATCH_MESSAGE));
  }

  @Test
  @DisplayName("Both flags true composes the real wallet client and passes the symmetric guard")
  void bothFlagsEnabledComposesWalletClient() {
    try (AnnotationConfigApplicationContext context =
        contextWith(
            Map.of(
                "slot.wallet.enabled", "true",
                "slot.sweeper.enabled", "true",
                "slot.wallet.base-url", "https://casino.example:8443",
                "slot.wallet.signing-private-key-pem", privatePem()),
            "prod")) {
      context.refresh();
      assertThat(context.getBean(WalletPort.class)).isInstanceOf(CasinoWalletClient.class);
      assertThat(context.getBean(WalletConfig.WalletActivationGuard.class)).isNotNull();
    }
  }

  @Test
  @DisplayName("Enabled mode with missing secret or unsafe base URL fails startup")
  void enabledModeValidatesConfigurationFailFast() {
    assertThatThrownBy(
            () -> {
              try (AnnotationConfigApplicationContext context =
                  contextWith(
                      Map.of(
                          "slot.wallet.enabled", "true",
                          "slot.sweeper.enabled", "true",
                          "slot.wallet.base-url", "https://casino.example:8443"),
                      "dev")) {
                context.refresh();
              }
            })
        .satisfies(ex ->
            assertThat(rootCause(ex))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("signing-private-key-pem"));

    assertThatThrownBy(
            () -> {
              try (AnnotationConfigApplicationContext context =
                  contextWith(
                      Map.of(
                          "slot.wallet.enabled", "true",
                          "slot.sweeper.enabled", "true",
                          "slot.wallet.base-url", "http://casino.example:8080",
                          "slot.wallet.signing-private-key-pem", privatePem()),
                      "dev")) {
                context.refresh();
              }
            })
        .satisfies(ex ->
            assertThat(rootCause(ex))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("https"));

    assertThatThrownBy(
            () -> {
              try (AnnotationConfigApplicationContext context =
                  contextWith(
                      Map.of(
                          "slot.wallet.enabled", "true",
                          "slot.sweeper.enabled", "true",
                          "slot.wallet.base-url", "http://localhost:8080",
                          "slot.wallet.signing-private-key-pem", privatePem()))) {
                context.refresh();
              }
            })
        .satisfies(ex ->
            assertThat(rootCause(ex))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("https"));
  }

  @Test
  @DisplayName("Production wiring cannot construct a plain-HTTP client, even for loopback")
  void productionWiringRejectsPlainHttp() {
    assertThatThrownBy(
            () -> {
              try (AnnotationConfigApplicationContext context =
                  contextWith(
                      Map.of(
                          "slot.wallet.enabled", "true",
                          "slot.sweeper.enabled", "true",
                          "slot.wallet.base-url", "http://localhost:8080",
                          "slot.wallet.signing-private-key-pem", privatePem()),
                      "prod")) {
                context.refresh();
              }
            })
        .satisfies(ex ->
            assertThat(rootCause(ex))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("https"));
  }

  @Test
  @DisplayName("Composition methods build a real client and symmetric guard checks both flags")
  void compositionMethods() {
    WalletConfig config = new WalletConfig();
    WalletProperties properties = new WalletProperties();
    properties.setBaseUrl("https://casino.example:8443");
    properties.setSigningPrivateKeyPem(privatePem());
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles("dev");
    ServiceJwtMinter minter = config.walletServiceJwtMinter(properties, CLOCK);
    WalletResilience resilience = config.walletResilience(properties, CLOCK);
    SlotMetrics metrics = new SlotMetrics(new SimpleMeterRegistry());
    WalletPort port =
        config.casinoWalletClient(properties, minter, resilience, Map::of, metrics, environment);
    assertThat(port).isInstanceOf(CasinoWalletClient.class);
    assertThat(config.walletActivationGuard(properties, new SweeperProperties())).isNotNull();
    properties.setEnabled(true);
    assertThatThrownBy(() -> config.walletActivationGuard(properties, new SweeperProperties()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(WalletConfig.ACTIVATION_MISMATCH_MESSAGE);
    SweeperProperties sweeper = new SweeperProperties();
    sweeper.setEnabled(true);
    properties.setEnabled(false);
    assertThatThrownBy(() -> config.walletActivationGuard(properties, sweeper))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(WalletConfig.ACTIVATION_MISMATCH_MESSAGE);
  }

  @Test
  @DisplayName("Unconfigured fallback reports lookup transient failure and preserves records")
  void unconfiguredFallbackLookup() {
    UnconfiguredWalletPort port = new UnconfiguredWalletPort();
    UUID roundId = UUID.randomUUID();
    UUID playerId = UUID.randomUUID();
    WagerLookupCommand command = new WagerLookupCommand(roundId, playerId, "classic-3reel", 100L);
    assertThat(port.lookupWager(command)).isEqualTo(LookupOutcome.TransientFailure.INSTANCE);
    assertThat(command.roundId()).isEqualTo(roundId);
    assertThat(command.playerId()).isEqualTo(playerId);
    assertThat(command.gameId()).isEqualTo("classic-3reel");
    assertThat(command.expectedAmountMinorUnits()).isEqualTo(100L);
  }
}
