package com.gnovoab.casino.slot.config;

import com.gnovoab.casino.slot.math.config.EffectiveLimits;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Effective ADR-006 ceilings used by math artifact validation. Defaults are the casino global
 * ceilings; deployments may configure tighter per-service caps here, but never looser than global.
 * Because slot-engine cannot query casino's runtime caps, these values must be kept in sync with
 * the configured per-service caps in casino (TENSION T-6).
 */
@ConfigurationProperties(prefix = "slot.math")
public class MathValidationProperties {

  private long maxWagerMinorUnits = EffectiveLimits.ADR_GLOBAL_MAX_WAGER_MINOR_UNITS;
  private long maxPayoutMinorUnits = EffectiveLimits.ADR_GLOBAL_MAX_PAYOUT_MINOR_UNITS;

  public long getMaxWagerMinorUnits() {
    return maxWagerMinorUnits;
  }

  public void setMaxWagerMinorUnits(long maxWagerMinorUnits) {
    this.maxWagerMinorUnits = maxWagerMinorUnits;
  }

  public long getMaxPayoutMinorUnits() {
    return maxPayoutMinorUnits;
  }

  public void setMaxPayoutMinorUnits(long maxPayoutMinorUnits) {
    this.maxPayoutMinorUnits = maxPayoutMinorUnits;
  }

  public EffectiveLimits toEffectiveLimits() {
    return new EffectiveLimits(maxWagerMinorUnits, maxPayoutMinorUnits);
  }
}
