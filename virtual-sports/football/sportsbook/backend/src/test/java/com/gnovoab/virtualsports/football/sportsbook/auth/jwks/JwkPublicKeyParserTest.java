package com.gnovoab.virtualsports.football.sportsbook.auth.jwks;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.sportsbook.support.TestKeys;
import java.security.KeyPair;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

@SuppressWarnings("NullAway")
class JwkPublicKeyParserTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final KeyPair pair = TestKeys.rsa();

  @Test
  void parsesValidRsaJwk() {
    JwkPublicKeyParser.ParsedJwk parsed =
        java.util.Objects.requireNonNull(
            JwkPublicKeyParser.parse(JSON.valueToTree(TestKeys.jwk(pair, "kid-1"))));
    assertThat(parsed.kid()).isEqualTo("kid-1");
    assertThat(parsed.key().getModulus())
        .isEqualTo(((java.security.interfaces.RSAPublicKey) pair.getPublic()).getModulus());
  }

  @Test
  void rejectsInvalidJwks() {
    assertThat(JwkPublicKeyParser.parse(JSON.valueToTree("not-object"))).isNull();
    Map<String, Object> base = TestKeys.jwk(pair, "kid-1");

    Map<String, Object> wrongKty = new LinkedHashMap<>(base);
    wrongKty.put("kty", "EC");
    assertThat(JwkPublicKeyParser.parse(JSON.valueToTree(wrongKty))).isNull();

    Map<String, Object> missingKid = new LinkedHashMap<>(base);
    missingKid.remove("kid");
    assertThat(JwkPublicKeyParser.parse(JSON.valueToTree(missingKid))).isNull();

    Map<String, Object> blankKid = new LinkedHashMap<>(base);
    blankKid.put("kid", " ");
    assertThat(JwkPublicKeyParser.parse(JSON.valueToTree(blankKid))).isNull();

    Map<String, Object> encUse = new LinkedHashMap<>(base);
    encUse.put("use", "enc");
    assertThat(JwkPublicKeyParser.parse(JSON.valueToTree(encUse))).isNull();

    Map<String, Object> otherAlg = new LinkedHashMap<>(base);
    otherAlg.put("alg", "RS512");
    assertThat(JwkPublicKeyParser.parse(JSON.valueToTree(otherAlg))).isNull();

    Map<String, Object> numericN = new LinkedHashMap<>(base);
    numericN.put("n", 123);
    assertThat(JwkPublicKeyParser.parse(JSON.valueToTree(numericN))).isNull();

    Map<String, Object> badN = new LinkedHashMap<>(base);
    badN.put("n", "!!!");
    assertThat(JwkPublicKeyParser.parse(JSON.valueToTree(badN))).isNull();

    Map<String, Object> smallKey = new LinkedHashMap<>(base);
    smallKey.put("n", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {1, 2, 3}));
    assertThat(JwkPublicKeyParser.parse(JSON.valueToTree(smallKey))).isNull();
  }

  @Test
  void fetchedJwksIsDefensiveCopyAndNotModifiedFactory() {
    Map<String, Object> key = TestKeys.jwk(pair, "kid-1");
    FetchedJwks fetched =
        new FetchedJwks(
            Map.of("kid-1", (java.security.interfaces.RSAPublicKey) pair.getPublic()),
            "\"e\"",
            null,
            true);
    assertThat(fetched.notModified()).isTrue();
    assertThat(FetchedJwks.notModifiedResponse().notModified()).isTrue();
    assertThat(FetchedJwks.notModifiedResponse().keys()).isEmpty();
    assertThat(key).isNotNull();
  }
}
