package com.gnovoab.casino.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.observation.Observation;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SensitiveHeaderObservationFilter Unit Tests (ADR-005, SEC-3)")
class SensitiveHeaderObservationFilterTest {

  private final SensitiveHeaderObservationFilter filter = new SensitiveHeaderObservationFilter();

  @Test
  @DisplayName(
      "TM-M3: Strips token/secret/jwt/password key-values from low and high cardinality attributes")
  void stripsExtendedSensitiveKeyFragments() {
    Observation.Context context = new Observation.Context();
    for (String key :
        new String[] {
          "http.request.header.x-api-token",
          "auth.secret.value",
          "service.jwt",
          "user.password",
          "http.request.header.x-auth-token"
        }) {
      context.addLowCardinalityKeyValue(io.micrometer.common.KeyValue.of(key, "sensitive"));
      context.addHighCardinalityKeyValue(io.micrometer.common.KeyValue.of(key, "sensitive"));
    }
    context.addLowCardinalityKeyValue(io.micrometer.common.KeyValue.of("http.method", "POST"));

    Observation.Context filtered = filter.map(context);

    for (String key :
        new String[] {
          "http.request.header.x-api-token",
          "auth.secret.value",
          "service.jwt",
          "user.password",
          "http.request.header.x-auth-token"
        }) {
      assertThat(filtered.getLowCardinalityKeyValue(key)).isNull();
      assertThat(filtered.getHighCardinalityKeyValue(key)).isNull();
    }
    assertThat(filtered.getLowCardinalityKeyValue("http.method")).isNotNull();
  }

  @Test
  @DisplayName(
      "SEC-3: Strips Cookie, Set-Cookie, and Authorization key-values from both low and high"
          + " cardinality observation attributes while keeping safe attributes")
  void stripsSensitiveHeaderKeyValues() {
    Observation.Context context = new Observation.Context();
    context.addLowCardinalityKeyValue(
        io.micrometer.common.KeyValue.of("http.request.header.cookie", "__Secure-casino_rt=rt_1"));
    context.addLowCardinalityKeyValue(
        io.micrometer.common.KeyValue.of("http.request.header.authorization", "Bearer secret"));
    context.addLowCardinalityKeyValue(io.micrometer.common.KeyValue.of("http.method", "POST"));

    context.addHighCardinalityKeyValue(
        io.micrometer.common.KeyValue.of(
            "http.response.header.set-cookie", "__Secure-casino_rt=x"));
    context.addHighCardinalityKeyValue(
        io.micrometer.common.KeyValue.of("Authorization", "Bearer secret2"));
    context.addHighCardinalityKeyValue(
        io.micrometer.common.KeyValue.of("http.url", "/v1/auth/refresh"));

    Observation.Context filtered = filter.map(context);

    assertThat(filtered.getLowCardinalityKeyValue("http.request.header.cookie")).isNull();
    assertThat(filtered.getLowCardinalityKeyValue("http.request.header.authorization")).isNull();
    assertThat(filtered.getLowCardinalityKeyValue("http.method"))
        .isNotNull()
        .extracting(io.micrometer.common.KeyValue::getValue)
        .isEqualTo("POST");

    assertThat(filtered.getHighCardinalityKeyValue("http.response.header.set-cookie")).isNull();
    assertThat(filtered.getHighCardinalityKeyValue("Authorization")).isNull();
    assertThat(filtered.getHighCardinalityKeyValue("http.url"))
        .isNotNull()
        .extracting(io.micrometer.common.KeyValue::getValue)
        .isEqualTo("/v1/auth/refresh");
  }
}
