package com.gnovoab.virtualsports.football.sportsbook.walletclient.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.sportsbook.config.WalletProperties;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import com.gnovoab.virtualsports.football.sportsbook.support.TestKeys;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ServiceJwtMinterTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final KeyPair pair = TestKeys.rsa();
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));

  private WalletProperties.ServiceJwt jwt(String key) {
    return new WalletProperties.ServiceJwt(
        "virtual-football",
        "virtual-football",
        "casino-wallet-internal",
        "virtual-football-2026-01",
        key,
        Duration.ofSeconds(60));
  }

  private ServiceJwtMinter minter() {
    return new ServiceJwtMinter(
        (java.security.interfaces.RSAPrivateKey) pair.getPrivate(), jwt(""), clock, JSON);
  }

  @Test
  void mintsVerifiableServiceJwtWithExpectedClaimsAndHeaders() throws Exception {
    String token = minter().mint();
    String[] parts = token.split("\\.");
    assertThat(parts).hasSize(3);
    Map<String, Object> header = JSON.readValue(Base64.getUrlDecoder().decode(parts[0]), Map.class);
    Map<String, Object> payload =
        JSON.readValue(Base64.getUrlDecoder().decode(parts[1]), Map.class);
    assertThat(header)
        .containsEntry("alg", "RS256")
        .containsEntry("typ", "service+jwt")
        .containsEntry("kid", "virtual-football-2026-01")
        .doesNotContainKey("crit");
    assertThat(payload)
        .containsEntry("iss", "virtual-football")
        .containsEntry("sub", "virtual-football")
        .containsEntry("aud", "casino-wallet-internal")
        .containsEntry("iat", (int) clock.instant().getEpochSecond())
        .containsEntry("exp", (int) (clock.instant().getEpochSecond() + 60));
    assertThat(UUID.fromString((String) payload.get("jti"))).isNotNull();
    String token2 = minter().mint();
    assertThat(token2).isNotEqualTo(token);
    Signature signature = Signature.getInstance("SHA256withRSA");
    signature.initVerify(pair.getPublic());
    signature.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
    assertThat(signature.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
  }

  @Test
  @SuppressWarnings("NullAway")
  void parsesPemAndBase64Pkcs8AndRejectsInvalid() {
    String base64 = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
    assertThat(ServiceJwtMinter.parsePrivateKey(base64)).isNotNull();
    assertThat(ServiceJwtMinter.parsePrivateKey(privateKeyPem(pair.getPrivate().getEncoded())))
        .isNotNull();
    assertThatThrownBy(() -> ServiceJwtMinter.parsePrivateKey(null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ServiceJwtMinter.parsePrivateKey(" "))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ServiceJwtMinter.parsePrivateKey("!!!"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ServiceJwtMinter.parsePrivateKey("AAAA"))
        .isInstanceOf(IllegalArgumentException.class);
    KeyPair small;
    try {
      var gen = java.security.KeyPairGenerator.getInstance("RSA");
      gen.initialize(1024);
      small = gen.generateKeyPair();
    } catch (Exception ex) {
      throw new RuntimeException(ex);
    }
    String smallKey = Base64.getEncoder().encodeToString(small.getPrivate().getEncoded());
    assertThatThrownBy(() -> ServiceJwtMinter.parsePrivateKey(smallKey))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void rejectsSmallSigningKeyInMinterConstructor() throws Exception {
    var gen = java.security.KeyPairGenerator.getInstance("RSA");
    gen.initialize(1024);
    var small = gen.generateKeyPair();
    assertThatThrownBy(() ->
            new ServiceJwtMinter(
                (java.security.interfaces.RSAPrivateKey) small.getPrivate(), jwt(""), clock, JSON))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static String privateKeyPem(byte[] encoded) {
    String label = "PRIVATE KEY";
    String base64 =
        Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(encoded);
    return "-----BEGIN " + label + "-----\n" + base64 + "\n-----END " + label + "-----";
  }
}
