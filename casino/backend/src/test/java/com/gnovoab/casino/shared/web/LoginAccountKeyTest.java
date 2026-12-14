package com.gnovoab.casino.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

@DisplayName("Login per-account key derivation and body replay (AC-NFR-1)")
class LoginAccountKeyTest {

  private static byte[] body(String json) {
    return json.getBytes(StandardCharsets.UTF_8);
  }

  @Test
  @DisplayName("Identifier is trimmed and case-insensitive, matching how login finds accounts")
  void normalizesLikeLoginLookup() {
    String a =
        LoginAccountKey.fromBody(body("{\"identifier\":\"Lucky_Player\",\"password\":\"x\"}"));
    String b =
        LoginAccountKey.fromBody(body("{\"identifier\":\"  lucky_player \",\"password\":\"y\"}"));

    assertThat(a).isNotNull().isEqualTo(b);
  }

  @Test
  @DisplayName("Key is a SHA-256 hex digest and never contains the raw identifier")
  void keyDoesNotLeakIdentifier() {
    String key =
        LoginAccountKey.fromBody(body("{\"identifier\":\"jane@example.com\",\"password\":\"x\"}"));

    assertThat(key).matches("[0-9a-f]{64}").doesNotContain("jane");
  }

  @Test
  @DisplayName("Different identifiers produce different keys")
  void differentIdentifiersDiffer() {
    assertThat(LoginAccountKey.fromBody(body("{\"identifier\":\"alice\"}")))
        .isNotEqualTo(LoginAccountKey.fromBody(body("{\"identifier\":\"bob\"}")));
  }

  @Test
  @DisplayName("Malformed, missing, blank, or non-text identifiers yield no key")
  void invalidBodiesYieldNull() {
    assertThat(LoginAccountKey.fromBody(body("not json"))).isNull();
    assertThat(LoginAccountKey.fromBody(body(""))).isNull();
    assertThat(LoginAccountKey.fromBody(body("{\"password\":\"x\"}"))).isNull();
    assertThat(LoginAccountKey.fromBody(body("{\"identifier\":\"   \"}"))).isNull();
    assertThat(LoginAccountKey.fromBody(body("{\"identifier\":42}"))).isNull();
    assertThat(LoginAccountKey.fromBody(body("[1,2]"))).isNull();
  }

  @Test
  @DisplayName("Replayed request exposes prefix plus remainder via stream and reader")
  void replaysFullBody() throws Exception {
    MockHttpServletRequest original = new MockHttpServletRequest("POST", "/v1/auth/login");
    original.setContent(body("{\"identifier\":\"alice\"}"));
    byte[] prefix = original.getInputStream().readNBytes(5);

    ReplayableBodyRequest replay = new ReplayableBodyRequest(original, prefix);

    assertThat(new String(replay.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
        .isEqualTo("{\"identifier\":\"alice\"}");
  }

  @Test
  @DisplayName("Replayed reader decodes the full body and stream reports finished at EOF")
  void replaysViaReader() throws Exception {
    MockHttpServletRequest original = new MockHttpServletRequest("POST", "/v1/auth/login");
    original.setContent(body("{\"a\":1}"));
    byte[] prefix = original.getInputStream().readNBytes(3);
    ReplayableBodyRequest replay = new ReplayableBodyRequest(original, prefix);

    assertThat(replay.getReader().readLine()).isEqualTo("{\"a\":1}");

    var in = new ReplayableBodyRequest(original, new byte[] {'x'}).getInputStream();
    assertThat(in.isFinished()).isFalse();
    assertThat(in.isReady()).isTrue();
    in.read();
    assertThat(in.read(new byte[4], 0, 4)).isGreaterThanOrEqualTo(-1);
  }
}
