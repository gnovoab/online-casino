package com.gnovoab.casino.wallet.config;

import java.math.BigDecimal;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Global wallet bounds and game-settlement properties (ADR-006 D5, BR-WG-6). */
@ConfigurationProperties(prefix = "casino.wallet")
public record WalletProperties(
    @DefaultValue("10000.00") @Nullable BigDecimal maxWagerAmount,
    @DefaultValue("1000000.00") @Nullable BigDecimal maxPayoutAmount,
    @DefaultValue("48") long selfExcludedPayoutWindowHours,
    @DefaultValue("1000") @Nullable BigDecimal highMultiplierThreshold) {

  public static final BigDecimal MIN_GAME_AMOUNT = new BigDecimal("0.01");
  private static final BigDecimal DEFAULT_MAX_WAGER = new BigDecimal("10000.00");
  private static final BigDecimal DEFAULT_MAX_PAYOUT = new BigDecimal("1000000.00");
  private static final BigDecimal DEFAULT_HIGH_MULTIPLIER = new BigDecimal("1000");

  public WalletProperties {
    if (maxWagerAmount == null) {
      maxWagerAmount = DEFAULT_MAX_WAGER;
    }
    if (maxPayoutAmount == null) {
      maxPayoutAmount = DEFAULT_MAX_PAYOUT;
    }
    if (selfExcludedPayoutWindowHours <= 0) {
      selfExcludedPayoutWindowHours = 48;
    }
    if (highMultiplierThreshold == null) {
      highMultiplierThreshold = DEFAULT_HIGH_MULTIPLIER;
    }
    if (highMultiplierThreshold.signum() <= 0) {
      throw new IllegalArgumentException("highMultiplierThreshold must be positive");
    }
  }

  @Override
  public BigDecimal maxWagerAmount() {
    return Objects.requireNonNull(maxWagerAmount);
  }

  @Override
  public BigDecimal maxPayoutAmount() {
    return Objects.requireNonNull(maxPayoutAmount);
  }

  @Override
  public BigDecimal highMultiplierThreshold() {
    return Objects.requireNonNull(highMultiplierThreshold);
  }
}
