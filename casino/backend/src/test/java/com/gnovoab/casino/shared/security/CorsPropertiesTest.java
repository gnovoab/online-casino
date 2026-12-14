package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("CorsProperties Unit Tests (ADR-005)")
class CorsPropertiesTest {

  @Test
  @DisplayName("ADR-005: Defaults to http://localhost:5173 when unconfigured or blank")
  void defaultsToLocalhostWhenEmpty() {
    assertThat(new CorsProperties(null).effectiveAllowedOrigins())
        .containsExactly("http://localhost:5173");
    assertThat(new CorsProperties(List.of()).effectiveAllowedOrigins())
        .containsExactly("http://localhost:5173");
    assertThat(new CorsProperties(List.of("   ")).effectiveAllowedOrigins())
        .containsExactly("http://localhost:5173");
  }

  @Test
  @DisplayName("ADR-005: Trims and returns exact configured origins")
  void returnsExactConfiguredOrigins() {
    CorsProperties props = new CorsProperties(List.of(" https://casino.example.com "));
    assertThat(props.effectiveAllowedOrigins()).containsExactly("https://casino.example.com");
  }

  @ParameterizedTest
  @ValueSource(strings = {"*", "null", "NULL", "https://*.example.com"})
  @DisplayName("ADR-005: Rejects wildcard or null allowed origins at startup")
  void rejectsWildcardOrNullOrigins(String forbiddenOrigin) {
    CorsProperties props = new CorsProperties(List.of(forbiddenOrigin));
    assertThatThrownBy(props::effectiveAllowedOrigins).isInstanceOf(IllegalStateException.class);
  }
}
