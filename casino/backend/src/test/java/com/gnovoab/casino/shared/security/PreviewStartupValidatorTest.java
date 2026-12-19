package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

@DisplayName("Preview Startup Validator Unit Tests (board #199 local-only fail-closed)")
class PreviewStartupValidatorTest {

  private static MockEnvironment env(String... profiles) {
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles(profiles);
    return environment;
  }

  private static PreviewStartupValidator validator(
      boolean enabled, boolean localOnly, MockEnvironment environment, String serverAddress) {
    return new PreviewStartupValidator(
        new PreviewProperties(enabled, localOnly), environment, serverAddress);
  }

  @Test
  @DisplayName("Preview profile accepts explicit opt-in and loopback server.address variants")
  void acceptsLoopbackPreviewConfiguration() {
    for (String address : new String[] {"127.0.0.1", "localhost", "::1", "[::1]", " LOCALHOST "}) {
      assertThatCode(() -> validator(true, true, env("preview"), address).validate())
          .doesNotThrowAnyException();
    }
  }

  @Test
  @DisplayName("Preview profile rejects disabled opt-in, non-local-only, and non-loopback bind")
  void rejectsUnsafePreviewConfiguration() {
    assertThatThrownBy(() -> validator(false, true, env("preview"), "127.0.0.1").validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("CASINO_PREVIEW_ENABLED");
    assertThatThrownBy(() -> validator(true, false, env("preview"), "127.0.0.1").validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("local-only");
    for (String address :
        new String[] {"", "0.0.0.0", "::", "192.168.1.10", "casino.example.com"}) {
      assertThatThrownBy(() -> validator(true, true, env("preview"), address).validate())
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("loopback server.address");
    }
  }

  @Test
  @DisplayName("Non-preview profiles are untouched unless local-only=true is set")
  void nonPreviewProfilesRemainUnchanged() {
    assertThatCode(() -> validator(false, false, env("dev"), "0.0.0.0").validate())
        .doesNotThrowAnyException();
    assertThatCode(() -> validator(false, false, env(), "").validate()).doesNotThrowAnyException();
    assertThatThrownBy(() -> validator(false, true, env("dev"), "127.0.0.1").validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("preview profile");
  }

  @Test
  @DisplayName("Combined dev,preview profiles still enforce preview local-only posture")
  void combinedProfilesEnforcePreviewPosture() {
    assertThatThrownBy(() -> validator(true, true, env("dev", "preview"), "0.0.0.0").validate())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("loopback server.address");
  }
}
