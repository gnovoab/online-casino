package com.gnovoab.casino.slot.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.gnovoab.casino.slot.math.config.GameCatalog;
import com.gnovoab.casino.slot.math.config.MathPackCatalog;
import com.gnovoab.casino.slot.round.persistence.RoundPersistence;
import com.gnovoab.casino.slot.round.saga.RoundSaga;
import com.gnovoab.casino.slot.round.sweeper.RoundSweeper;
import com.gnovoab.casino.slot.round.sweeper.SweeperSettings;
import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.shared.TracePropagation;
import com.gnovoab.casino.slot.testsupport.RsaTestSupport;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;

@DisplayName("SweeperConfig — enabled-only scheduler wiring")
class SweeperConfigTest {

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

    @Bean
    RoundPersistence roundPersistence() {
      return mock(RoundPersistence.class);
    }

    @Bean
    RoundSaga roundSaga() {
      return mock(RoundSaga.class);
    }

    @Bean
    GameCatalog gameCatalog() {
      return mock(GameCatalog.class);
    }

    @Bean
    MathPackCatalog mathPackCatalog() {
      return mock(MathPackCatalog.class);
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

  private static AnnotationConfigApplicationContext contextWith(Map<String, Object> properties) {
    AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    context
        .getEnvironment()
        .getPropertySources()
        .addFirst(new MapPropertySource("test", properties));
    context.register(WalletConfig.class, SweeperConfig.class, Dependencies.class);
    context.refresh();
    return context;
  }

  @Test
  @DisplayName("Default disabled configuration creates no sweeper bean and enables no scheduling")
  void disabledConfigurationHasNoSweeperOrScheduling() {
    try (AnnotationConfigApplicationContext context =
        contextWith(Map.of("slot.wallet.enabled", "false", "slot.sweeper.enabled", "false"))) {
      assertThat(context.getBeansOfType(RoundSweeper.class)).isEmpty();
      assertThat(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class)).isEmpty();
      assertThat(context.getBean(SweeperSettings.class)).isEqualTo(SweeperSettings.defaults());
    }
  }

  @Test
  @DisplayName("Both flags enabled registers the sweeper bean and activates scheduling")
  void bothFlagsEnabledRegistersSweeperAndScheduling() {
    try (AnnotationConfigApplicationContext context =
        contextWith(
            Map.of(
                "slot.wallet.enabled", "true",
                "slot.sweeper.enabled", "true",
                "slot.wallet.base-url", "https://casino.example:8443",
                "slot.wallet.signing-private-key-pem", privatePem(),
                "slot.sweeper.poll-interval", "30s"))) {
      assertThat(context.getBeansOfType(RoundSweeper.class)).hasSize(1);
      assertThat(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class)).hasSize(1);
    }
  }

  @Test
  @DisplayName("Default wallet retry budget is 34s and fits inside the default 5m sweeper lease")
  void defaultLeaseFloorCoversWalletRetryBudget() {
    assertThat(new WalletProperties().sweeperLeaseFloor())
        .isEqualTo(java.time.Duration.ofSeconds(34));
    assertThat(SweeperSettings.defaults().leaseDuration())
        .isGreaterThanOrEqualTo(new WalletProperties().sweeperLeaseFloor());
  }

  @Test
  @DisplayName("Enabled sweeper+wallet rejects a lease shorter than the configured wallet budget")
  void leaseShorterThanWalletBudgetFailsFast() {
    assertThatThrownBy(
            () -> {
              try (AnnotationConfigApplicationContext context =
                  contextWith(
                      Map.of(
                          "slot.wallet.enabled", "true",
                          "slot.sweeper.enabled", "true",
                          "slot.wallet.base-url", "https://casino.example:8443",
                          "slot.wallet.signing-private-key-pem", privatePem(),
                          "slot.sweeper.lease-duration", "30s"))) {
                context.refresh();
              }
            })
        .satisfies(ex -> {
          Throwable root = ex;
          while (root.getCause() != null) {
            root = root.getCause();
          }
          assertThat(root)
              .isInstanceOf(IllegalStateException.class)
              .hasMessageContaining("lease-duration must be at least")
              .hasMessageContaining("PT34S");
        });
  }
}
