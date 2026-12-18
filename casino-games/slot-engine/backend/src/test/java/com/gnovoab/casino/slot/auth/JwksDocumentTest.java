package com.gnovoab.casino.slot.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.testsupport.RsaTestSupport;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("JwksDocument — strict RSA JWKS parser")
class JwksDocumentTest {

  private final KeyPair keyPair = RsaTestSupport.sharedKeyPair();

  private byte[] bytes(String json) {
    return json.getBytes(StandardCharsets.UTF_8);
  }

  @Test
  @DisplayName("Parses a valid RS256 RSA JWK and returns the public key keyed by kid")
  void parsesValidJwks() {
    Map<String, RSAPublicKey> keys =
        JwksDocument.parse(bytes(RsaTestSupport.jwksJson(keyPair, "kid-1")));
    assertThat(keys).containsOnlyKeys("kid-1");
    RSAPublicKey parsed = java.util.Objects.requireNonNull(keys.get("kid-1"));
    assertThat(parsed.getModulus()).isEqualTo(((RSAPublicKey) keyPair.getPublic()).getModulus());
    assertThat(parsed.getPublicExponent())
        .isEqualTo(((RSAPublicKey) keyPair.getPublic()).getPublicExponent());
  }

  @Test
  @DisplayName("Ignores non-sig/encryption or non-RS256 keys when a usable key is present")
  void ignoresIncompatibleKeysButRejectsWhenNoneUsable() {
    String compatible = RsaTestSupport.jwksJson(keyPair, "good-kid");
    String extras =
        "{\"kty\":\"RSA\",\"use\":\"enc\",\"kid\":\"enc-kid\",\"n\":\"AQAB\",\"e\":\"AQAB\"},"
            + "{\"kty\":\"EC\",\"use\":\"sig\",\"kid\":\"ec-kid\"},"
            + "{\"kty\":\"RSA\",\"use\":\"sig\",\"alg\":\"PS256\",\"kid\":\"ps-kid\","
            + "\"n\":\"AQAB\",\"e\":\"AQAB\"},";
    String withExtras = compatible.replace("[{", "[" + extras + "{");
    assertThat(JwksDocument.parse(bytes(withExtras))).containsOnlyKeys("good-kid");

    String onlyIncompatible =
        "{\"keys\":[{\"kty\":\"EC\",\"use\":\"sig\",\"kid\":\"ec-kid\"},"
            + "{\"kty\":\"RSA\",\"use\":\"enc\",\"kid\":\"enc-kid\"}]}";
    assertThatThrownBy(() -> JwksDocument.parse(bytes(onlyIncompatible)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("no usable");
  }

  @Test
  @DisplayName("Tolerates unknown top-level/key properties and skips nested values")
  void skipsUnknownProperties() {
    String json =
        "{\"issuer\":\"casino\",\"extra\":{\"nested\":[1,2]},"
            + "\"keys\":[{\"kty\":\"RSA\",\"use\":\"sig\",\"alg\":\"RS256\",\"kid\":\"k1\","
            + "\"x5c\":[\"ignored\"],\"n\":\""
            + RsaTestSupport.encodeUnsigned(((RSAPublicKey) keyPair.getPublic()).getModulus())
            + "\",\"e\":\""
            + RsaTestSupport.encodeUnsigned(
                ((RSAPublicKey) keyPair.getPublic()).getPublicExponent())
            + "\"}]}";
    assertThat(JwksDocument.parse(bytes(json))).containsOnlyKeys("k1");
  }

  @Test
  @DisplayName("Rejects malformed documents, missing keys, and trailing content")
  void rejectsMalformedDocuments() {
    assertThatThrownBy(() -> JwksDocument.parse(new byte[0]))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> JwksDocument.parse(bytes("[]")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> JwksDocument.parse(bytes("{}")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> JwksDocument.parse(bytes("{\"keys\":[]}")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> JwksDocument.parse(bytes("{\"keys\":{}}")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> JwksDocument.parse(bytes("{\"keys\":[")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> JwksDocument.parse(bytes("{\"keys\":[1]}")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> JwksDocument.parse(bytes("{\"keys\":[{\"kty\":\"RSA\"}]}")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("missing required fields");
    assertThatThrownBy(() -> JwksDocument.parse(bytes("{\"keys\":[],\"keys\":[]}")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasStackTraceContaining("Duplicate");
    assertThatThrownBy(
            () -> JwksDocument.parse(bytes(RsaTestSupport.jwksJson(keyPair, "k") + "{}")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("trailing");
    assertThatThrownBy(() -> JwksDocument.parse(bytes("{\"keys\":[{\"kty\":\"RSA\"}")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> JwksDocument.parse(bytes("{\"keys\":[{\"kty\":\"RSA\",")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> JwksDocument.parse(bytes("{\"keys\":[{\"kty\":1}]}")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> JwksDocument.parse(bytes("{\"keys\":[{\"kty\":\"RSA\",\"kid\":\"\"}]}")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            JwksDocument.parse(
                bytes("{\"keys\":[{\"kty\":\"RSA\",\"kid\":\"k\",\"n\":\"!!\",\"e\":\"AQAB\"}]}")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            JwksDocument.parse(
                bytes("{\"keys\":[{\"kty\":\"RSA\",\"kid\":\"k\",\"n\":\"\",\"e\":\"AQAB\"}]}")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> JwksDocument.parse(bytes("{\"root\":1")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> JwksDocument.parse(bytes("{\"keys[]\":[]}")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> JwksDocument.parse(bytes("{")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("Rejects duplicate kid, weak modulus, small exponent, and too many keys")
  void rejectsSecurityAndLimitViolations() {
    String jwk = RsaTestSupport.jwksJson(keyPair, "dup");
    String inner = jwk.substring("{\"keys\":[".length(), jwk.length() - 2);
    assertThatThrownBy(() -> JwksDocument.parse(bytes("{\"keys\":[" + inner + "," + inner + "]}")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("duplicate kid");

    KeyPair weak = RsaTestSupport.generateKeyPair(1024);
    assertThatThrownBy(() -> JwksDocument.parse(bytes(RsaTestSupport.jwksJson(weak, "weak"))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("2048");

    String smallExponent =
        "{\"keys\":[{\"kty\":\"RSA\",\"kid\":\"k\",\"n\":\""
            + RsaTestSupport.encodeUnsigned(((RSAPublicKey) keyPair.getPublic()).getModulus())
            + "\",\"e\":\"AQAB\"}]}";
    // AQAB is 65537; use 3 (Aw) to violate exponent floor.
    assertThatThrownBy(() ->
            JwksDocument.parse(
                bytes(
                    "{\"keys\":[{\"kty\":\"RSA\",\"kid\":\"k\",\"n\":\""
                        + RsaTestSupport.encodeUnsigned(
                            ((RSAPublicKey) keyPair.getPublic()).getModulus())
                        + "\",\"e\":\"Aw\"}]}")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("65537");
    assertThat(JwksDocument.parse(bytes(smallExponent))).containsOnlyKeys("k");

    StringBuilder many = new StringBuilder("{\"keys\":[");
    for (int i = 0; i < 33; i++) {
      if (i > 0) {
        many.append(',');
      }
      many.append(
          "{\"kty\":\"RSA\",\"kid\":\"k"
              + i
              + "\",\"n\":\""
              + RsaTestSupport.encodeUnsigned(((RSAPublicKey) keyPair.getPublic()).getModulus())
              + "\",\"e\":\""
              + RsaTestSupport.encodeUnsigned(
                  ((RSAPublicKey) keyPair.getPublic()).getPublicExponent())
              + "\"}");
    }
    many.append("]}");
    assertThatThrownBy(() -> JwksDocument.parse(bytes(many.toString())))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("too many");
    assertThatThrownBy(() -> JwksDocument.parse(new byte[70_000]))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
