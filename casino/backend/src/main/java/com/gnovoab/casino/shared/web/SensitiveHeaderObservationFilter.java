package com.gnovoab.casino.shared.web;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationFilter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Strips any observation key-value whose key references {@code cookie}, {@code set-cookie}, or
 * {@code authorization} so sensitive authentication headers can never leak into OpenTelemetry spans
 * or Micrometer metrics (ADR-005 / SEC-3).
 */
@Component
public class SensitiveHeaderObservationFilter implements ObservationFilter {

  @Override
  public Observation.Context map(Observation.Context context) {
    List<String> lowToRemove = new ArrayList<>();
    for (KeyValue kv : context.getLowCardinalityKeyValues()) {
      if (isSensitiveKey(kv.getKey())) {
        lowToRemove.add(kv.getKey());
      }
    }
    for (String key : lowToRemove) {
      context.removeLowCardinalityKeyValue(key);
    }

    List<String> highToRemove = new ArrayList<>();
    for (KeyValue kv : context.getHighCardinalityKeyValues()) {
      if (isSensitiveKey(kv.getKey())) {
        highToRemove.add(kv.getKey());
      }
    }
    for (String key : highToRemove) {
      context.removeHighCardinalityKeyValue(key);
    }
    return context;
  }

  private static boolean isSensitiveKey(String key) {
    String normalized = key.toLowerCase(Locale.ROOT);
    return normalized.contains("cookie") || normalized.contains("authorization");
  }
}
