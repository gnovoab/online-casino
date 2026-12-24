package com.gnovoab.virtualsports.football.engine.snapshot.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.engine.testsupport.JwtTestSupport;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SnapshotReaderKeyLoader — fail-fast reader key validation")
class SnapshotReaderKeyLoaderTest {

  private static final KeyPair KEYS = JwtTestSupport.rsaKeyPair();

  private static SnapshotProperties props(boolean readerEnabled, String publicKeys) {
    return props(
        Map.of(
            "virtual-football-sportsbook",
            new SnapshotProperties.Reader(readerEnabled, publicKeys)));
  }

  private static SnapshotProperties props(Map<String, SnapshotProperties.Reader> readers) {
    return new SnapshotProperties(true, "virtual-football-engine-snapshot", 60, 120, 0, readers);
  }

  @Test
  @DisplayName("loads a valid multi-kid PEM public key map for an enabled reader")
  void loadsValidKeyMap() {
    KeyPair second = JwtTestSupport.rsaKeyPair();
    String json =
        "{\"kid-1\":"
            + quote(JwtTestSupport.pemPublicKey(KEYS.getPublic()))
            + ",\"kid-2\":"
            + quote(JwtTestSupport.pemPublicKey(second.getPublic()))
            + "}";

    Map<String, SnapshotReaderVerifier.ReaderKeySet> loaded =
        SnapshotReaderKeyLoader.load(props(true, json));

    assertThat(loaded).containsKey("virtual-football-sportsbook");
    assertThat(Objects.requireNonNull(loaded.get("virtual-football-sportsbook")).enabled())
        .isTrue();
    assertThat(Objects.requireNonNull(loaded.get("virtual-football-sportsbook")).publicKeys())
        .containsOnlyKeys("kid-1", "kid-2");
  }

  @Test
  @DisplayName("disabled snapshot toggle skips reader key requirements")
  void disabledSnapshotSkipsValidation() {
    SnapshotProperties disabled = new SnapshotProperties(false, "aud", 60, 120, 0, Map.of());

    assertThat(SnapshotReaderKeyLoader.load(disabled)).isEmpty();
    assertThat(SnapshotReaderKeyLoader.load(disabledApi(""))).isEmpty();
  }

  @Test
  @DisplayName("disabled snapshot toggle still validates supplied keys and loads none of them")
  void disabledSnapshotValidatesSuppliedKeys() {
    String valid = JwtTestSupport.publicKeysJson("kid-1", KEYS.getPublic());
    assertThat(SnapshotReaderKeyLoader.load(disabledApi(valid))).isEmpty();

    String weak =
        JwtTestSupport.publicKeysJson("weak", JwtTestSupport.rsaKeyPair(1024).getPublic());
    for (String invalid : new String[] {"not-json", "{}", "{\"kid-1\":\"nope\"}", weak}) {
      assertThatThrownBy(() -> SnapshotReaderKeyLoader.load(disabledApi(invalid)))
          .isInstanceOf(IllegalStateException.class);
    }
  }

  private static SnapshotProperties disabledApi(String publicKeys) {
    return new SnapshotProperties(
        false,
        "virtual-football-engine-snapshot",
        60,
        120,
        0,
        Map.of("virtual-football-sportsbook", new SnapshotProperties.Reader(true, publicKeys)));
  }

  @Test
  @DisplayName("enabled snapshot rejects missing readers, empty keys, and invalid key material")
  void rejectsInvalidConfiguration() {
    assertThatThrownBy(() -> SnapshotReaderKeyLoader.load(props(Map.of())))
        .isInstanceOf(IllegalStateException.class);

    assertThatThrownBy(() ->
            SnapshotReaderKeyLoader.load(
                props(Map.of(" ", new SnapshotProperties.Reader(true, "{}")))))
        .isInstanceOf(IllegalStateException.class);

    assertThatThrownBy(() -> SnapshotReaderKeyLoader.load(props(true, "")))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> SnapshotReaderKeyLoader.load(props(true, "not-json")))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> SnapshotReaderKeyLoader.load(props(true, "[]")))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> SnapshotReaderKeyLoader.load(props(true, "{}")))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() ->
            SnapshotReaderKeyLoader.load(props(true, "{\"kid\":" + quote(privateKeyPem()) + "}")))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> SnapshotReaderKeyLoader.load(props(true, "{\"kid\":\"not-a-pem\"}")))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> SnapshotReaderKeyLoader.load(props(true, "{\"kid\":123}")))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() ->
            SnapshotReaderKeyLoader.load(
                props(true, "{\"kid\":\"-----BEGIN PUBLIC KEY-----!!!-----END PUBLIC KEY-----\"}")))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("rejects RSA keys shorter than 2048 bits")
  void rejectsWeakRsaKey() {
    KeyPair weak = JwtTestSupport.rsaKeyPair(1024);
    String json = JwtTestSupport.publicKeysJson("weak", weak.getPublic());

    assertThatThrownBy(() -> SnapshotReaderKeyLoader.load(props(true, json)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("2048");
  }

  @Test
  @DisplayName("disabled reader with valid key map still parses keys; invalid keys fail fast")
  void disabledReaderWithKeysStillValidated() {
    String json = JwtTestSupport.publicKeysJson("kid-1", KEYS.getPublic());
    Map<String, SnapshotReaderVerifier.ReaderKeySet> loaded =
        SnapshotReaderKeyLoader.load(props(false, json));
    assertThat(Objects.requireNonNull(loaded.get("virtual-football-sportsbook")).enabled())
        .isFalse();
    assertThat(Objects.requireNonNull(loaded.get("virtual-football-sportsbook")).publicKeys())
        .containsKey("kid-1");

    Map<String, SnapshotReaderVerifier.ReaderKeySet> empty =
        SnapshotReaderKeyLoader.load(props(false, ""));
    assertThat(Objects.requireNonNull(empty.get("virtual-football-sportsbook")).publicKeys())
        .isEmpty();
  }

  private static String privateKeyPem() {
    String label = "PRIVATE KEY";
    String base64 =
        Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
            .encodeToString(KEYS.getPrivate().getEncoded());
    return "-----BEGIN " + label + "-----\n" + base64 + "\n-----END " + label + "-----";
  }

  private static String quote(String value) {
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
  }
}
