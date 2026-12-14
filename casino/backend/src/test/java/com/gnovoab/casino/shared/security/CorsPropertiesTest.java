package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("CorsProperties Unit Tests (ADR-005, SEC-2, PD-4)")
class CorsPropertiesTest {

  @Test
  @DisplayName("SEC-2: Defaults to http://localhost:5173 only when allowDevDefault=true")
  void defaultsToLocalhostOnlyInDev() {
    assertThat(new CorsProperties(null, true).effectiveAllowedOrigins())
        .containsExactly("http://localhost:5173");
    assertThat(new CorsProperties(List.of(), true).effectiveAllowedOrigins())
        .containsExactly("http://localhost:5173");
    assertThat(new CorsProperties(List.of("   "), true).effectiveAllowedOrigins())
        .containsExactly("http://localhost:5173");
  }

  @Test
  @DisplayName("SEC-2: Fails fast outside dev when allowedOrigins is missing or blank")
  void failsFastOutsideDevWhenEmptyOrBlank() {
    assertThatThrownBy(() -> new CorsProperties(null, false).effectiveAllowedOrigins())
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new CorsProperties(List.of(), false).effectiveAllowedOrigins())
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new CorsProperties(List.of("  "), false).effectiveAllowedOrigins())
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("SEC-2: Accepts exact https origin outside dev and http/https in dev")
  void acceptsValidExactOrigins() {
    assertThat(
            new CorsProperties(List.of(" https://casino.example.com:8443 "), false)
                .effectiveAllowedOrigins())
        .containsExactly("https://casino.example.com:8443");
    assertThat(new CorsProperties(List.of("http://localhost:5173"), true).effectiveAllowedOrigins())
        .containsExactly("http://localhost:5173");
  }

  @Test
  @DisplayName("SEC-2: Rejects http:// origin outside dev profile")
  void rejectsHttpOriginOutsideDev() {
    CorsProperties props = new CorsProperties(List.of("http://casino.example.com"), false);
    assertThatThrownBy(props::effectiveAllowedOrigins).isInstanceOf(IllegalStateException.class);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "*",
        "null",
        "NULL",
        "https://*.example.com",
        "https://casino.example.com/",
        "https://casino.example.com/app",
        "https://casino.example.com?foo=bar",
        "https://casino.example.com#frag",
        "https://user:pass@casino.example.com",
        "ftp://casino.example.com",
        "casino.example.com",
        "https://",
        "http://bad host"
      })
  @DisplayName("SEC-2 & PD-4: Rejects wildcard, null, non-origin URI components, or malformed URIs")
  void rejectsInvalidOriginSyntax(String forbiddenOrigin) {
    CorsProperties props = new CorsProperties(List.of(forbiddenOrigin), true);
    assertThatThrownBy(props::effectiveAllowedOrigins).isInstanceOf(IllegalStateException.class);
  }
}
