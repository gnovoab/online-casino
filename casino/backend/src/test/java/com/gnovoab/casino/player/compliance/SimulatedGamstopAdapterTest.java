package com.gnovoab.casino.player.compliance;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.observation.ObservationRegistry;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SimulatedGamstopAdapter Unit Tests")
class SimulatedGamstopAdapterTest {

  private final SimulatedGamstopAdapter adapter =
      new SimulatedGamstopAdapter(ObservationRegistry.NOOP);

  @Test
  @DisplayName("Returns NOT_EXCLUDED for standard email")
  void checkStandardEmailReturnsNotExcluded() {
    assertThat(adapter.check(request("player@example.com"))).isEqualTo(GamstopOutcome.NOT_EXCLUDED);
  }

  @Test
  @DisplayName("Returns EXCLUDED for gamstop-excluded email prefix")
  void checkExcludedPrefixReturnsExcluded() {
    assertThat(adapter.check(request("gamstop-excluded@example.com")))
        .isEqualTo(GamstopOutcome.EXCLUDED);
  }

  @Test
  @DisplayName("Returns PREVIOUSLY_EXCLUDED for gamstop-previous email prefix")
  void checkPreviousPrefixReturnsPreviouslyExcluded() {
    assertThat(adapter.check(request("gamstop-previous@example.com")))
        .isEqualTo(GamstopOutcome.PREVIOUSLY_EXCLUDED);
  }

  @Test
  @DisplayName("Returns UNAVAILABLE for gamstop-unavailable email prefix")
  void checkUnavailablePrefixReturnsUnavailable() {
    assertThat(adapter.check(request("gamstop-unavailable@example.com")))
        .isEqualTo(GamstopOutcome.UNAVAILABLE);
  }

  private static GamstopCheckRequest request(String email) {
    return new GamstopCheckRequest("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA", email);
  }
}
