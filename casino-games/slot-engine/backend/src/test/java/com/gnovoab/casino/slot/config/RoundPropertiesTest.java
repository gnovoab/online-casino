package com.gnovoab.casino.slot.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.round.RoundSettings;
import com.gnovoab.casino.slot.round.saga.RoundSaga;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("RoundProperties — stage-0 backoff compatibility alias (N4)")
class RoundPropertiesTest {

  @Test
  @DisplayName("Default initial wager backoff matches shared round.saga stage 0")
  void defaultMatchesSharedBackoffStageZero() {
    RoundSettings settings = new RoundProperties().toSettings();
    assertThat(settings.initialWagerBackoff()).isEqualTo(Duration.ofSeconds(30));
    assertThat(settings.initialWagerBackoff()).isEqualTo(RoundSaga.backoff(0));
  }

  @Test
  @DisplayName("Drifting initial wager backoff away from stage 0 fails fast")
  void mismatchedInitialBackoffFailsFast() {
    RoundProperties properties = new RoundProperties();
    properties.setInitialWagerBackoffSeconds(31);
    assertThatThrownBy(properties::toSettings)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("compatibility alias");

    properties.setInitialWagerBackoffSeconds(0);
    assertThatThrownBy(properties::toSettings)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("positive");
  }
}
