package com.gnovoab.casino.wallet.config;

import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Global wallet bounds and game-settlement properties (ADR-006 D5, BR-WG-6). */
@ConfigurationProperties(prefix = "casino.wallet")
public record WalletProperties(
    @DefaultValue("10000.00") BigDecimal maxWagerAmount,
    @DefaultValue("1000000.00") BigDecimal maxPayoutAmount,
    @DefaultValue("48") long selfExcludedPayoutWindowHours) {

  public static final BigDecimal MIN_GAME_AMOUNT = new BigDecimal("0.01");

  public WalletProperties {
    if (maxWagerAmount == null) {
      maxWagerAmount = new BigDecimal("10000.00");
    }
    if (maxPayoutAmount == null) {
      maxPayoutAmount = new BigDecimal("1000000.00");
    }
    if (selfExcludedPayoutWindowHours <= 0) {
      selfExcludedPayoutWindowHours = 48;
    }
  }
}
