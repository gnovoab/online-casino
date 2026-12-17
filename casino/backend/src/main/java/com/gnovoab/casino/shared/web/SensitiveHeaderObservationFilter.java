package com.gnovoab.casino.shared.web;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationFilter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Strips any observation key-value whose key references sensitive credential material ({@code
 * cookie}, {@code authorization}, {@code token}, {@code secret}, {@code jwt}, {@code password}) so
 * authentication data can never leak into OpenTelemetry spans or Micrometer metrics (ADR-005 /
 * ADR-006 TM-M3).
 */
@Component
public class SensitiveHeaderObservationFilter implements ObservationFilter {

  private static final List<String> SENSITIVE_KEY_FRAGMENTS =
      List.of("cookie", "authorization", "token", "secret", "jwt", "password");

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
    return SENSITIVE_KEY_FRAGMENTS.stream().anyMatch(normalized::contains);
  }
}
