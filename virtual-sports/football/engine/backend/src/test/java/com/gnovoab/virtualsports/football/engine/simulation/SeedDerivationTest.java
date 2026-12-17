package com.gnovoab.virtualsports.football.engine.simulation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Engine SeedDerivation")
class SeedDerivationTest {

  @Test
  @DisplayName("derives the same long deterministically for identical input parts")
  void derivesDeterministicLong() {
    long first = SeedDerivation.deriveLong("match-seed", "virtual-league-s1", "vf-20261217-010");
    long second = SeedDerivation.deriveLong("match-seed", "virtual-league-s1", "vf-20261217-010");

    assertThat(first).isEqualTo(second);
    assertThat(SeedDerivation.deriveLong("fixture", "a", "b")).isEqualTo(3229427169768592856L);
  }

  @Test
  @DisplayName("differs when any part or namespace changes")
  void differsForDifferentInputs() {
    long base = SeedDerivation.deriveLong("fixture", "a", "b");

    assertThat(SeedDerivation.deriveLong("fixture", "a", "c")).isNotEqualTo(base);
    assertThat(SeedDerivation.deriveLong("fixture", "a")).isNotEqualTo(base);
    assertThat(SeedDerivation.deriveLong("other", "a", "b")).isNotEqualTo(base);
  }
}
