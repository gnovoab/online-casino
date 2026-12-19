package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

@DisplayName("Preview Startup Validator Unit Tests (board #199 local-only fail-closed)")
class PreviewStartupValidatorTest {

  private static final String LOOPBACK_DB = "jdbc:postgresql://127.0.0.1:55432/casino";

  private static MockEnvironment env(String... profiles) {
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles(profiles);
    return environment;
  }

  private static JwtProperties jwt(@Nullable String privateKey, @Nullable String publicKey) {
    return new JwtProperties("issuer", "casino-api", 900, 7, privateKey, publicKey, true, null);
  }

  private static PreviewStartupValidator validator(
      boolean enabled,
      boolean localOnly,
      MockEnvironment environment,
      String serverAddress,
      String datasourceUrl,
      CorsProperties cors,
      JwtProperties jwt) {
    environment.setProperty("server.address", serverAddress);
    environment.setProperty("spring.datasource.url", datasourceUrl);
    return new PreviewStartupValidator(
        new PreviewProperties(enabled, localOnly), environment, cors, jwt);
  }

  private static PreviewStartupValidator preview(
      MockEnvironment environment, String serverAddress, String datasourceUrl) {
    return validator(
        true,
        true,
        environment,
        serverAddress,
        datasourceUrl,
        new CorsProperties(List.of("http://127.0.0.1:14173"), false, true),
        jwt(null, null));
  }

  @Test
  @DisplayName(
      "Preview profile accepts explicit opt-in, loopback bind, loopback DB, no ambient keys")
  void acceptsLoopbackPreviewConfiguration() {
    for (String address : new String[] {"127.0.0.1", "localhost", "::1", "[::1]", " LOCALHOST "}) {
      assertThatCode(() -> preview(env("preview"), address, LOOPBACK_DB).validate())
          .doesNotThrowAnyException();
    }
    for (String url :
        new String[] {
          "jdbc:postgresql://127.0.0.1:55432/casino",
          " jdbc:postgresql://localhost:5432/casino ",
          "jdbc:postgresql://[::1]:5432/casino?sslmode=disable"
        }) {
      assertThatCode(() -> preview(env("preview"), "127.0.0.1", url).validate())
          .doesNotThrowAnyException();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"dev,preview", "preview,dev"})
  @DisplayName("Combining dev and preview in either order fails closed")
  void combinedPreviewAndDevRejectedInBothOrders(String profileList) {
    MockEnvironment environment = env(profileList.split(","));
    assertThatThrownBy(() -> preview(environment, "127.0.0.1", LOOPBACK_DB).validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("cannot be combined with dev");
  }

  @Test
  @DisplayName(
      "Preview profile rejects disabled opt-in, non-local-only, dev CORS default, ambient keys")
  void rejectsUnsafePreviewConfiguration() {
    CorsProperties previewCors = new CorsProperties(List.of("http://127.0.0.1:14173"), false, true);
    assertThatThrownBy(() ->
            validator(
                    false,
                    true,
                    env("preview"),
                    "127.0.0.1",
                    LOOPBACK_DB,
                    previewCors,
                    jwt(null, null))
                .validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("CASINO_PREVIEW_ENABLED");
    assertThatThrownBy(() ->
            validator(
                    true,
                    false,
                    env("preview"),
                    "127.0.0.1",
                    LOOPBACK_DB,
                    previewCors,
                    jwt(null, null))
                .validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("local-only");
    assertThatThrownBy(() ->
            validator(
                    true,
                    true,
                    env("preview"),
                    "127.0.0.1",
                    LOOPBACK_DB,
                    new CorsProperties(List.of("http://localhost:5173"), true, false),
                    jwt(null, null))
                .validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("allow-dev-default=false");
    assertThatThrownBy(() ->
            validator(
                    true,
                    true,
                    env("preview"),
                    "127.0.0.1",
                    LOOPBACK_DB,
                    new CorsProperties(List.of("https://casino.example.com"), false, true),
                    jwt(null, null))
                .validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("loopback CORS origins only");
    assertThatThrownBy(() ->
            validator(
                    true,
                    true,
                    env("preview"),
                    "127.0.0.1",
                    LOOPBACK_DB,
                    previewCors,
                    jwt("-----BEGIN " + "PRIVATE KEY-----", null))
                .validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("ephemeral JWT keys");
    assertThatThrownBy(() ->
            validator(
                    true,
                    true,
                    env("preview"),
                    "127.0.0.1",
                    LOOPBACK_DB,
                    previewCors,
                    jwt(null, "-----BEGIN PUBLIC KEY-----"))
                .validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("ephemeral JWT keys");
  }

  @Test
  @DisplayName("Preview profile rejects non-loopback server.address and datasource URL")
  void rejectsNonLoopbackAddressAndDatasource() {
    for (String address :
        new String[] {"", "0.0.0.0", "::", "192.168.1.10", "casino.example.com"}) {
      assertThatThrownBy(() -> preview(env("preview"), address, LOOPBACK_DB).validate())
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("loopback server.address");
    }
    for (String url :
        new String[] {
          "",
          "jdbc:postgresql://192.168.1.10:5432/casino",
          "jdbc:postgresql://db.example.com:5432/casino",
          "jdbc:postgresql://127.0.0.2:5432/casino",
          "jdbc:h2:mem:casino",
          "postgresql://127.0.0.1:5432/casino"
        }) {
      assertThatThrownBy(() -> preview(env("preview"), "127.0.0.1", url).validate())
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("loopback PostgreSQL datasource URL");
    }
  }

  @Test
  @DisplayName("Non-preview profiles untouched unless local-only or loopback-http CORS is set")
  void nonPreviewProfilesRemainUnchanged() {
    CorsProperties prodCors =
        new CorsProperties(List.of("https://casino.example.com"), false, false);
    assertThatCode(() ->
            validator(
                    false,
                    false,
                    env("dev"),
                    "0.0.0.0",
                    "jdbc:postgresql://db.example.com:5432/casino",
                    prodCors,
                    jwt("k", "k"))
                .validate())
        .doesNotThrowAnyException();
    assertThatCode(
            () -> validator(false, false, env(), "", "", prodCors, jwt(null, null)).validate())
        .doesNotThrowAnyException();
    assertThatThrownBy(() ->
            validator(false, true, env("dev"), "127.0.0.1", LOOPBACK_DB, prodCors, jwt(null, null))
                .validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("preview profile");
    assertThatThrownBy(() ->
            validator(
                    false,
                    false,
                    env("dev"),
                    "127.0.0.1",
                    LOOPBACK_DB,
                    new CorsProperties(List.of("http://127.0.0.1:14173"), false, true),
                    jwt(null, null))
                .validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("preview-only");
  }
}
