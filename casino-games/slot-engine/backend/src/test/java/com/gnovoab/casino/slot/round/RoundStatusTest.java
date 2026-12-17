package com.gnovoab.casino.slot.round;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Round lifecycle enums and value records")
class RoundStatusTest {

  @Test
  @DisplayName(
      "Positive allowlist active states are exactly INITIATED, WAGER_UNKNOWN, PAYOUT_PENDING")
  void activeStatesArePositiveAllowlist() {
    assertThat(RoundStatus.ACTIVE_STATES)
        .containsExactlyInAnyOrder(
            RoundStatus.INITIATED, RoundStatus.WAGER_UNKNOWN, RoundStatus.PAYOUT_PENDING);
    assertThat(RoundStatus.INITIATED.isActive()).isTrue();
    assertThat(RoundStatus.WAGER_UNKNOWN.isActive()).isTrue();
    assertThat(RoundStatus.PAYOUT_PENDING.isActive()).isTrue();
    assertThat(RoundStatus.SETTLED.isActive()).isFalse();
    assertThat(RoundStatus.FAILED.isActive()).isFalse();
    assertThat(RoundStatus.RECONCILIATION_REQUIRED.isActive()).isFalse();
    assertThat(RoundStatus.values()).hasSize(6);
  }

  @Test
  @DisplayName("RoundSettings retains its timing components")
  void roundSettingsRoundTrip() {
    RoundSettings settings =
        new RoundSettings(Duration.ofMinutes(2), Duration.ofSeconds(60), Duration.ofSeconds(30), 2);
    assertThat(settings.syncWagerGrace()).isEqualTo(Duration.ofMinutes(2));
    assertThat(settings.syncPayoutGrace()).isEqualTo(Duration.ofSeconds(60));
    assertThat(settings.initialWagerBackoff()).isEqualTo(Duration.ofSeconds(30));
    assertThat(settings.pollRetryAfterSeconds()).isEqualTo(2);
  }
}
