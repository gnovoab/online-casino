package com.gnovoab.casino.slot.config;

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
@EnableConfigurationProperties(WalletProperties.class)
public class WalletConfig {

  public static final String RECOVERY_UNAVAILABLE_MESSAGE =
      "slot.wallet.enabled=true rejected: recovery not available until Slice 3";

  @Bean
  @ConditionalOnProperty(prefix = "slot.wallet", name = "enabled", havingValue = "true")
  public ServiceJwtMinter walletServiceJwtMinter(WalletProperties properties, Clock clock) {
    return properties.toServiceJwtMinter(clock);
  }

  @Bean
  @ConditionalOnProperty(prefix = "slot.wallet", name = "enabled", havingValue = "true")
  public WalletResilience walletResilience(WalletProperties properties, Clock clock) {
    return properties.toWalletResilience(clock);
  }

  @Bean
  @Primary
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

  @Bean
  @ConditionalOnProperty(prefix = "slot.wallet", name = "enabled", havingValue = "true")
  @DependsOn({"walletServiceJwtMinter", "walletResilience", "casinoWalletClient"})
  public Object walletActivationGuard() {
    throw new IllegalStateException(RECOVERY_UNAVAILABLE_MESSAGE);
  }
}
