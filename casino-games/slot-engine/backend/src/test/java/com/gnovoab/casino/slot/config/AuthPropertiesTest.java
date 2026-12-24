package com.gnovoab.casino.slot.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.gnovoab.casino.slot.shared.TracePropagation;
import java.net.URI;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

class AuthPropertiesTest {

  private static final String PATH = "/.well-known/jwks.json";

  private static AuthProperties properties(String jwksUrl) {
    AuthProperties properties = new AuthProperties();
    properties.setJwksUrl(jwksUrl);
    return properties;
  }

  private static MockEnvironment environment(String... profiles) {
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles(profiles);
    return environment;
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "dev", "test", "prod"})
  @DisplayName("HTTPS JWKS URLs are accepted in every profile")
  void httpsAccepted(String profile) {
    String url = "https://casino.example" + PATH;
    MockEnvironment environment = profile.isEmpty() ? environment() : environment(profile);
    assertThat(properties(url).jwksUri(environment)).isEqualTo(URI.create(url));
  }

  @ParameterizedTest
  @CsvSource({
    "dev, localhost",
    "dev, LOCALHOST",
    "dev, 127.0.0.1",
    "dev, [::1]",
    "test, localhost",
    "test, 127.0.0.1"
  })
  @DisplayName("Plain HTTP is accepted for a loopback host under dev or test")
  void loopbackHttpAccepted(String profile, String host) {
    String url = "http://" + host + ":8080" + PATH;
    assertThat(properties(url).jwksUri(environment(profile))).isEqualTo(URI.create(url));
  }

  @ParameterizedTest
  @CsvSource({
    "dev, http://casino.example" + PATH,
    "dev, http://casino-backend:8080" + PATH,
    "test, http://10.0.0.5:8080" + PATH,
    "dev, http://localhost.example.com" + PATH,
    "dev, http://127.0.0.1.example.com" + PATH,
    "prod, http://localhost:8080" + PATH,
    "uat, http://127.0.0.1:8080" + PATH
  })
  @DisplayName("Plain HTTP is rejected off loopback or outside dev/test")
  void plainHttpRejected(String profile, String url) {
    assertThatThrownBy(() -> properties(url).validate(environment(profile)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("slot.auth.jwks-url must use https")
        .hasMessageNotContaining(url);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "/.well-known/jwks.json",
        "ftp://casino.example/jwks.json",
        "https://user:secret@casino.example/jwks.json",
        "https://casino.example/jwks.json?key=1",
        "https://casino.example/jwks.json#fragment",
        "https://casino example/jwks.json"
      })
  @DisplayName("Malformed or decorated JWKS URLs are rejected")
  void malformedRejected(String url) {
    assertThatThrownBy(() -> properties(url).validate(environment("dev")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("slot.auth.jwks-url");
  }

  @ParameterizedTest
  @ValueSource(strings = {"prod", "uat"})
  @DisplayName("The default loopback HTTP URL fails startup wiring outside dev/test")
  void defaultUrlFailsStartupOutsideDevAndTest(String profile) {
    AuthProperties properties = new AuthProperties();
    assertThatThrownBy(() ->
            new AuthConfig()
                .jwksFetcher(properties, mock(TracePropagation.class), environment(profile)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("slot.auth.jwks-url must use https");
  }
}
