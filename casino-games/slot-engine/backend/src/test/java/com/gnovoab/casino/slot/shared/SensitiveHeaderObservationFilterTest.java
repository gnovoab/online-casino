package com.gnovoab.casino.slot.shared;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SensitiveHeaderObservationFilter Unit Tests")
class SensitiveHeaderObservationFilterTest {

  private final SensitiveHeaderObservationFilter filter = new SensitiveHeaderObservationFilter();

  @Test
  @DisplayName("Removes authorization and cookie observation keys from both cardinalities")
  void removesSensitiveKeys() {
    Observation.Context context = new Observation.Context();
    context.addLowCardinalityKeyValue(KeyValue.of("http.method", "POST"));
    context.addLowCardinalityKeyValue(
        KeyValue.of("http.request.header.authorization", "Bearer secret"));
    context.addLowCardinalityKeyValue(KeyValue.of("http.request.header.cookie", "session=secret"));
    context.addHighCardinalityKeyValue(KeyValue.of("http.url", "http://localhost"));
    context.addHighCardinalityKeyValue(
        KeyValue.of("http.response.header.Set-Cookie", "session=secret"));
    context.addHighCardinalityKeyValue(KeyValue.of("custom.Authorization-Header", "Bearer secret"));

    Observation.Context mapped = filter.map(context);

    assertThat(mapped).isSameAs(context);
    assertThat(keysOf(mapped.getLowCardinalityKeyValues())).containsExactly("http.method");
    assertThat(keysOf(mapped.getHighCardinalityKeyValues())).containsExactly("http.url");
  }

  @Test
  @DisplayName("Leaves non-sensitive observation keys untouched")
  void leavesNonSensitiveKeys() {
    Observation.Context context = new Observation.Context();
    context.addLowCardinalityKeyValue(KeyValue.of("http.route", "/v1/slots/info"));
    context.addHighCardinalityKeyValue(KeyValue.of("http.user_agent", "test-agent"));

    filter.map(context);

    assertThat(keysOf(context.getLowCardinalityKeyValues())).containsExactly("http.route");
    assertThat(keysOf(context.getHighCardinalityKeyValues())).containsExactly("http.user_agent");
  }

  private static List<String> keysOf(Iterable<KeyValue> keyValues) {
    List<String> keys = new ArrayList<>();
    keyValues.forEach(kv -> keys.add(kv.getKey()));
    return keys;
  }
}
