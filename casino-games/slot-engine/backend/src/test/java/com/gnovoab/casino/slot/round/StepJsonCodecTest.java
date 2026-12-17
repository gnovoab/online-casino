package com.gnovoab.casino.slot.round;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.math.kernel.StepEvent;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("StepJsonCodec — persisted/wire steps envelope")
class StepJsonCodecTest {

  @Test
  @DisplayName("Serializes all four step event types with contract field names")
  void serializesAllStepTypes() {
    List<StepEvent> steps =
        List.of(
            new StepEvent.SpinLand(List.of(List.of("CHERRY"), List.of("BELL"))),
            new StepEvent.PaylineWin("LINE_1", "CHERRY", 3, 500L),
            new StepEvent.ScatterWin("SCATTER", 3, 50L, 1_000L),
            new StepEvent.RoundComplete(1_500L));

    String json = StepJsonCodec.toJson(steps);
    List<Map<String, Object>> decoded = StepJsonCodec.fromJson(json);

    assertThat(decoded).hasSize(4);
    assertThat(decoded.get(0)).containsEntry("type", "SPIN_LAND").containsKey("grid");
    assertThat(decoded.get(1))
        .containsEntry("type", "PAYLINE_WIN")
        .containsEntry("paylineId", "LINE_1")
        .containsEntry("symbolId", "CHERRY")
        .containsEntry("matchCount", 3)
        .containsEntry("lineWinMinorUnits", 500);
    assertThat(decoded.get(2))
        .containsEntry("type", "SCATTER_WIN")
        .containsEntry("scatterCount", 3)
        .containsEntry("scatterPayCredits", 50)
        .containsEntry("winMinorUnits", 1000);
    assertThat(decoded.get(3))
        .containsEntry("type", "ROUND_COMPLETE")
        .containsEntry("totalWinMinorUnits", 1500);
  }

  @Test
  @DisplayName("Empty list serializes to empty JSON array")
  void emptyList() {
    assertThat(StepJsonCodec.toJson(List.of())).isEqualTo("[]");
    assertThat(StepJsonCodec.fromJson("[]")).isEmpty();
  }

  @Test
  @DisplayName("Malformed persisted JSON fails loudly")
  void malformedJsonFails() {
    assertThatThrownBy(() -> StepJsonCodec.fromJson("not-json"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("steps JSON");
  }
}
