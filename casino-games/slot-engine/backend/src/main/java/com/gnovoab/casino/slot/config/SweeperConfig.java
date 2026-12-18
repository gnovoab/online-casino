package com.gnovoab.casino.slot.config;

import com.gnovoab.casino.slot.math.config.GameCatalog;
import com.gnovoab.casino.slot.math.config.MathPackCatalog;
import com.gnovoab.casino.slot.round.persistence.RoundPersistence;
import com.gnovoab.casino.slot.round.saga.RoundSaga;
import com.gnovoab.casino.slot.round.sweeper.RoundSweeper;
import com.gnovoab.casino.slot.round.sweeper.SweeperProperties;
import com.gnovoab.casino.slot.round.sweeper.SweeperSettings;
import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.walletclient.WalletPort;
import java.time.Clock;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableConfigurationProperties({SweeperProperties.class, WalletProperties.class})
public class SweeperConfig {

  @Bean
  public SweeperSettings sweeperSettings(
      SweeperProperties properties, WalletProperties walletProperties) {
    SweeperSettings settings = properties.toSettings();
    if (properties.isEnabled() && walletProperties.isEnabled()) {
      Duration floor = walletProperties.sweeperLeaseFloor();
      if (settings.leaseDuration().compareTo(floor) < 0) {
        throw new IllegalStateException(
            "slot.sweeper.lease-duration must be at least the configured wallet lookup/payout"
                + " retry budget ("
                + floor
                + ") when slot.wallet.enabled and slot.sweeper.enabled are true");
      }
    }
    return settings;
  }

  /**
   * Scheduler and sweeper bean exist only when {@code slot.sweeper.enabled=true};
   * {@code @EnableScheduling} is not activated in the default disabled configuration.
   */
  @Configuration
  @ConditionalOnProperty(prefix = "slot.sweeper", name = "enabled", havingValue = "true")
  @EnableScheduling
  static class SweeperRuntimeConfig {

    @Bean(destroyMethod = "shutdown")
    public RoundSweeper roundSweeper(
        RoundPersistence persistence,
        RoundSaga saga,
        WalletPort walletPort,
        GameCatalog gameCatalog,
        MathPackCatalog mathPackCatalog,
        Clock clock,
        SlotMetrics slotMetrics,
        SweeperSettings settings) {
      return new RoundSweeper(
          persistence,
          saga,
          walletPort,
          gameCatalog,
          mathPackCatalog,
          clock,
          slotMetrics,
          settings);
    }
  }
}
