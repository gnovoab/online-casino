package com.gnovoab.virtualsports.football.engine.simulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Engine SeededRng deterministic adapter")
class SeededRngTest {

  @Test
  @DisplayName("replays the exact same sequence for the same seed")
  void replaysSameSequenceForSameSeed() {
    SeededRng first = new SeededRng(42L);
    SeededRng second = new SeededRng(42L);

    assertThat(first.nextLong()).isEqualTo(-5025562857975149833L);
    assertThat(second.nextLong()).isEqualTo(-5025562857975149833L);
    assertThat(first.nextInt(10, 20)).isEqualTo(18).isEqualTo(second.nextInt(10, 20));
    assertThat(first.nextDouble()).isEqualTo(0.047939305137387644d).isEqualTo(second.nextDouble());
  }

  @Test
  @DisplayName("nextInt uses exclusive upper bound and rejects empty ranges")
  void nextIntValidatesBounds() {
    SeededRng rng = new SeededRng(7L);

    assertThat(rng.nextInt(5, 6)).isEqualTo(5);
    assertThatThrownBy(() -> rng.nextInt(5, 5))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("boundExclusive");
    assertThatThrownBy(() -> rng.nextInt(6, 5))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("boundExclusive");
  }
}
