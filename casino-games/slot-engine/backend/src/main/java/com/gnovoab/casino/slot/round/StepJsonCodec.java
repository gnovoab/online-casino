package com.gnovoab.casino.slot.round;

import com.gnovoab.casino.slot.math.kernel.StepEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Converts kernel steps to the persisted/wire JSON array envelope (architecture §11.4). */
public final class StepJsonCodec {

  private static final TypeReference<List<Map<String, Object>>> STEPS_TYPE =
      new TypeReference<>() {};
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private StepJsonCodec() {}

  public static String toJson(List<StepEvent> steps) {
    List<Map<String, Object>> wire = new ArrayList<>(steps.size());
    for (StepEvent step : steps) {
      Map<String, Object> object = new LinkedHashMap<>();
      if (step instanceof StepEvent.SpinLand spinLand) {
        object.put("type", "SPIN_LAND");
        object.put("grid", spinLand.reels());
      } else if (step instanceof StepEvent.PaylineWin paylineWin) {
        object.put("type", "PAYLINE_WIN");
        object.put("paylineId", paylineWin.paylineId());
        object.put("symbolId", paylineWin.symbolId());
        object.put("matchCount", paylineWin.matchCount());
        object.put("lineWinMinorUnits", paylineWin.winMinorUnits());
      } else if (step instanceof StepEvent.ScatterWin scatterWin) {
        object.put("type", "SCATTER_WIN");
        object.put("scatterCount", scatterWin.scatterCount());
        object.put("scatterPayCredits", scatterWin.payInCredits());
        object.put("winMinorUnits", scatterWin.winMinorUnits());
      } else if (step instanceof StepEvent.RoundComplete roundComplete) {
        object.put("type", "ROUND_COMPLETE");
        object.put("totalWinMinorUnits", roundComplete.totalWinMinorUnits());
      } else {
        throw new IllegalStateException("Unsupported step event: " + step.getClass().getName());
      }
      wire.add(object);
    }
    try {
      return MAPPER.writeValueAsString(wire);
    } catch (JacksonException ex) {
      throw new IllegalStateException("Unable to serialize step events", ex);
    }
  }

  public static List<Map<String, Object>> fromJson(String json) {
    try {
      return MAPPER.readValue(json, STEPS_TYPE);
    } catch (JacksonException ex) {
      throw new IllegalStateException("Unable to read persisted steps JSON", ex);
    }
  }
}
