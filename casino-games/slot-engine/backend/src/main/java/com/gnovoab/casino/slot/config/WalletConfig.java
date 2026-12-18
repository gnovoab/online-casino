package com.gnovoab.casino.slot.config;

import com.gnovoab.casino.slot.round.sweeper.SweeperProperties;
import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.shared.TracePropagation;
import com.gnovoab.casino.slot.walletclient.WalletPort;
import com.gnovoab.casino.slot.walletclient.http.CasinoWalletClient;
import com.gnovoab.casino.slot.walletclient.http.ServiceJwtMinter;
import com.gnovoab.casino.slot.walletclient.http.WalletResilience;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;

@Configuration
@EnableConfigurationProperties({WalletProperties.class, SweeperProperties.class})
public class WalletConfig {

  public static final String ACTIVATION_MISMATCH_MESSAGE =
      "slot.wallet.enabled and slot.sweeper.enabled must be set together (both true or both false):"
          + " wallet activation requires the reconciliation sweeper and the sweeper requires the"
          + " wallet client";

  /**
   * Symmetric fail-fast activation guard in all profiles (ADR-SL-08/N3). Both flags default to
   * {@code false}; production activation is deployment configuration gated by release approval.
   */
  @Bean
  public WalletActivationGuard walletActivationGuard(
      WalletProperties walletProperties, SweeperProperties sweeperProperties) {
    if (walletProperties.isEnabled() != sweeperProperties.isEnabled()) {
      throw new IllegalStateException(ACTIVATION_MISMATCH_MESSAGE);
    }
    return new WalletActivationGuard();
  }

  @Bean
  @DependsOn("walletActivationGuard")
  @ConditionalOnProperty(prefix = "slot.wallet", name = "enabled", havingValue = "true")
  public ServiceJwtMinter walletServiceJwtMinter(WalletProperties properties, Clock clock) {
    return properties.toServiceJwtMinter(clock);
  }

  @Bean
  @DependsOn("walletActivationGuard")
  @ConditionalOnProperty(prefix = "slot.wallet", name = "enabled", havingValue = "true")
  public WalletResilience walletResilience(WalletProperties properties, Clock clock) {
    return properties.toWalletResilience(clock);
  }

  @Bean
  @Primary
  @DependsOn("walletActivationGuard")
  @ConditionalOnProperty(prefix = "slot.wallet", name = "enabled", havingValue = "true")
  public WalletPort casinoWalletClient(
      WalletProperties properties,
      ServiceJwtMinter walletServiceJwtMinter,
      WalletResilience walletResilience,
      TracePropagation tracePropagation,
      SlotMetrics slotMetrics,
      Environment environment) {
    properties.validateEnabledConfiguration(environment);
    return new CasinoWalletClient(
        properties.baseUrlUri(),
        walletServiceJwtMinter,
        walletResilience,
        tracePropagation,
        slotMetrics,
        properties.getConnectTimeout(),
        properties.getWagerReadTimeout(),
        properties.getPayoutReadTimeout(),
        properties.getLookupReadTimeout());
  }

  /** Marker bean proving the symmetric activation guard ran during startup. */
  public static final class WalletActivationGuard {
    private WalletActivationGuard() {}
  }
}
