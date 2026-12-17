package com.gnovoab.casino.slot.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.math.config.EffectiveLimits;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("MathValidationProperties — effective ADR-006 ceilings configuration")
class MathValidationPropertiesTest {

  @Test
  @DisplayName("Defaults match ADR-006 global ceilings and map to EffectiveLimits")
  void defaultsMatchAdrGlobals() {
    MathValidationProperties properties = new MathValidationProperties();
    assertThat(properties.getMaxWagerMinorUnits())
        .isEqualTo(EffectiveLimits.ADR_GLOBAL_MAX_WAGER_MINOR_UNITS);
    assertThat(properties.getMaxPayoutMinorUnits())
        .isEqualTo(EffectiveLimits.ADR_GLOBAL_MAX_PAYOUT_MINOR_UNITS);
    EffectiveLimits limits = properties.toEffectiveLimits();
    assertThat(limits.maxWagerAmountMinorUnits()).isEqualTo(1_000_000L);
    assertThat(limits.maxPayoutAmountMinorUnits()).isEqualTo(100_000_000L);
  }

  @Test
  @DisplayName("Tighter configured caps flow through and looser caps fail fast")
  void customCaps() {
    MathValidationProperties properties = new MathValidationProperties();
    properties.setMaxWagerMinorUnits(50_000L);
    properties.setMaxPayoutMinorUnits(5_000_000L);
    EffectiveLimits limits = properties.toEffectiveLimits();
    assertThat(limits.maxWagerAmountMinorUnits()).isEqualTo(50_000L);
    assertThat(limits.maxPayoutAmountMinorUnits()).isEqualTo(5_000_000L);

    properties.setMaxWagerMinorUnits(1_000_001L);
    assertThatThrownBy(properties::toEffectiveLimits).isInstanceOf(IllegalArgumentException.class);
  }
}
