package com.gnovoab.casino.slot.math.kernel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.math.RngPort;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("WeightedDraws — exact positive total weights and bounded unbiased RngPort calls")
class WeightedDrawsTest {

  private static final WeightedTable TABLE =
      new WeightedTable(
          "T1", List.of(new WeightedEntry("SEVEN", 3L), new WeightedEntry("BELL", 1L)));

  @Test
  @DisplayName("Sums weights exactly and draws over exact total weight without modulo reduction")
  void sumsAndDraws() {
    assertThat(WeightedDraws.totalWeight(TABLE)).isEqualTo(4L);
    assertThat(
            WeightedDraws.drawSymbol(
                TABLE,
                bound -> {
                  assertThat(bound).isEqualTo(4);
                  return 0;
                }))
        .isEqualTo("SEVEN");
    assertThat(WeightedDraws.drawSymbol(TABLE, bound -> 2)).isEqualTo("SEVEN");
    assertThat(WeightedDraws.drawSymbol(TABLE, bound -> 3)).isEqualTo("BELL");
  }

  @Test
  @DisplayName("Rejects non-positive/too-large total weights and out-of-range RNG draws")
  void rejectsInvalidTableOrDraw() {
    WeightedTable empty = new WeightedTable("E", List.of());
    assertThat(WeightedDraws.totalWeight(empty)).isZero();
    assertThatThrownBy(() -> WeightedDraws.drawSymbol(empty, bound -> 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("total weight");
    WeightedTable negative = new WeightedTable("N", List.of(new WeightedEntry("SEVEN", -1L)));
    assertThatThrownBy(() -> WeightedDraws.drawSymbol(negative, bound -> 0))
        .isInstanceOf(IllegalArgumentException.class);
    WeightedTable tooLarge =
        new WeightedTable("L", List.of(new WeightedEntry("SEVEN", 3_000_000_000L)));
    assertThatThrownBy(() -> WeightedDraws.drawSymbol(tooLarge, bound -> 0))
        .isInstanceOf(IllegalArgumentException.class);
    WeightedTable overflow =
        new WeightedTable(
            "O",
            List.of(new WeightedEntry("SEVEN", Long.MAX_VALUE), new WeightedEntry("BELL", 1L)));
    assertThatThrownBy(() -> WeightedDraws.totalWeight(overflow))
        .isInstanceOf(ArithmeticException.class);
    assertThatThrownBy(() -> WeightedDraws.drawSymbol(TABLE, bound -> 4))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("outside");
    assertThatThrownBy(() -> WeightedDraws.drawSymbol(TABLE, bound -> -1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("outside");
  }

  @Test
  @DisplayName("RngPort implementation can be substituted for deterministic tests")
  void rngPortContract() {
    RngPort rng =
        new RngPort() {
          @Override
          public int nextInt(int bound) {
            return bound - 1;
          }
        };
    assertThat(WeightedDraws.drawSymbol(TABLE, rng)).isEqualTo("BELL");
  }
}
