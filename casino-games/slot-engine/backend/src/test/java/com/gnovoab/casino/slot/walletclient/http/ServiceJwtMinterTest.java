package com.gnovoab.casino.slot.walletclient.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.RSAKeyGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("ServiceJwtMinter — per-attempt RS256 Service JWT")
class ServiceJwtMinterTest {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
  private static final Pattern DOT = Pattern.compile("\\.");
  private static final String KID = "slot-key-1";
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-18T10:00:00Z"), ZoneOffset.UTC);
  private static final KeyPair VALID_KEYS = generateKeys(2048, 65537);
  private static final KeyPair OTHER_KEYS = generateKeys(2048, 65537);
  private static final KeyPair WEAK_KEYS = generateKeys(1024, 65537);
  private static final KeyPair LOW_EXPONENT_KEYS = generateKeys(2048, 3);

  private static KeyPair generateKeys(int bits, int exponent) {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(new RSAKeyGenParameterSpec(bits, BigInteger.valueOf(exponent)));
      return generator.generateKeyPair();
    } catch (Exception ex) {
      throw new IllegalStateException("Unable to generate RSA test key pair", ex);
    }
  }

  private static String marker(String label, boolean begin) {
    return "-----" + (begin ? "BEGIN" : "END") + " " + label + "-----";
  }

  private static String pem(String label, byte[] der) {
    String body = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der);
    return marker(label, true) + "\n" + body + "\n" + marker(label, false);
  }

  private static String privatePem(KeyPair keyPair) {
    return pem("PRIVATE KEY", keyPair.getPrivate().getEncoded());
  }

  private static String publicPem(KeyPair keyPair) {
    return pem("PUBLIC KEY", keyPair.getPublic().getEncoded());
  }

  private static ServiceJwtMinter minter(
      @Nullable String kid,
      int ttl,
      @Nullable String privatePem,
      @Nullable String publicPem,
      Clock clock) {
    return new ServiceJwtMinter(
        kid,
        ServiceJwtMinter.SERVICE_ISSUER,
        ServiceJwtMinter.WALLET_AUDIENCE,
        ttl,
        privatePem,
        publicPem,
        clock);
  }

  private static Map<String, Object> decodeJson(String encoded) {
    byte[] bytes = Base64.getUrlDecoder().decode(encoded);
    return MAPPER.readValue(new String(bytes, StandardCharsets.UTF_8), MAP_TYPE);
  }

  private static String[] tokenParts(String token) {
    String[] parts = DOT.split(token);
    assertThat(parts).hasSize(3);
    return parts;
  }

  private static long longClaim(Map<String, Object> claims, String name) {
    return ((Number) Objects.requireNonNull(claims.get(name))).longValue();
  }

  private static void verifySignature(String token, PublicKey publicKey) {
    String[] parts = tokenParts(token);
    try {
      Signature verifier = Signature.getInstance("SHA256withRSA");
      verifier.initVerify(publicKey);
      verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
      assertThat(verifier.verify(Base64.getUrlDecoder().decode(parts[2])))
          .as("RS256 signature")
          .isTrue();
    } catch (Exception ex) {
      throw new AssertionError("Signature verification failed", ex);
    }
  }

  @Test
  @DisplayName("Mints exact RS256 service JWT header, claims, signature, and fresh jti")
  void mintsExactRs256ServiceJwtWithFreshJti() {
    ServiceJwtMinter minter = minter(KID, 60, privatePem(VALID_KEYS), null, CLOCK);

    String token = minter.mint();
    verifySignature(token, VALID_KEYS.getPublic());
    String[] parts = tokenParts(token);
    Map<String, Object> header = decodeJson(parts[0]);
    Map<String, Object> claims = decodeJson(parts[1]);

    assertThat(header)
        .containsOnlyKeys("alg", "typ", "kid")
        .containsEntry("alg", "RS256")
        .containsEntry("typ", "service+jwt")
        .containsEntry("kid", KID)
        .doesNotContainKey("crit");
    long issuedAt = CLOCK.instant().getEpochSecond();
    assertThat(claims)
        .containsOnlyKeys("iss", "sub", "aud", "iat", "exp", "jti")
        .containsEntry("iss", ServiceJwtMinter.SERVICE_ISSUER)
        .containsEntry("sub", ServiceJwtMinter.SERVICE_ISSUER)
        .containsEntry("aud", ServiceJwtMinter.WALLET_AUDIENCE);
    assertThat(longClaim(claims, "iat")).isEqualTo(issuedAt);
    assertThat(longClaim(claims, "exp")).isEqualTo(issuedAt + 60);
    UUID.fromString((String) claims.get("jti"));

    String second = minter.mint();
    assertThat(second).isNotEqualTo(token);
    assertThat(decodeJson(tokenParts(second)[1]).get("jti")).isNotEqualTo(claims.get("jti"));
    assertThat(decodeJson(tokenParts(second)[1]).get("iat")).isEqualTo(claims.get("iat"));

    assertThat(minter.kid()).isEqualTo(KID);
    assertThat(minter.issuer()).isEqualTo(ServiceJwtMinter.SERVICE_ISSUER);
    assertThat(minter.audience()).isEqualTo(ServiceJwtMinter.WALLET_AUDIENCE);
    assertThat(minter.ttlSeconds()).isEqualTo(60);
  }

  @Test
  @DisplayName("Accepts ttl boundaries 1 and 60 and rejects values outside 1..60")
  void enforcesTtlBounds() {
    assertThat(ServiceJwtMinter.DEFAULT_TTL_SECONDS).isEqualTo(60);
    assertThat(ServiceJwtMinter.HARD_MAX_TTL_SECONDS).isEqualTo(60);
    ServiceJwtMinter oneSecond = minter(KID, 1, privatePem(VALID_KEYS), null, CLOCK);
    Map<String, Object> claims = decodeJson(tokenParts(oneSecond.mint())[1]);
    assertThat(longClaim(claims, "exp") - longClaim(claims, "iat")).isEqualTo(1L);
    assertThat(minter(KID, 60, privatePem(VALID_KEYS), null, CLOCK).ttlSeconds()).isEqualTo(60);

    for (int ttl : new int[] {0, -1, 61, 300}) {
      assertThatThrownBy(() -> minter(KID, ttl, privatePem(VALID_KEYS), null, CLOCK))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("between 1 and 60");
    }
    assertThat(ServiceJwtMinter.HARD_MAX_TTL_SECONDS).isEqualTo(60);
  }

  @Test
  @DisplayName("Requires exact issuer/audience and a bounded required kid")
  void enforcesIssuerAudienceAndKid() {
    String privatePem = privatePem(VALID_KEYS);
    assertThatThrownBy(() ->
            new ServiceJwtMinter(
                KID,
                "other-service",
                ServiceJwtMinter.WALLET_AUDIENCE,
                60,
                privatePem,
                null,
                CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("issuer");
    assertThatThrownBy(() ->
            new ServiceJwtMinter(
                KID, null, ServiceJwtMinter.WALLET_AUDIENCE, 60, privatePem, null, CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("issuer");
    assertThatThrownBy(() ->
            new ServiceJwtMinter(
                KID,
                ServiceJwtMinter.SERVICE_ISSUER,
                "other-audience",
                60,
                privatePem,
                null,
                CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("audience");
    assertThatThrownBy(() ->
            new ServiceJwtMinter(
                KID, ServiceJwtMinter.SERVICE_ISSUER, null, 60, privatePem, null, CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("audience");

    for (String kid :
        new String[] {null, "", "   ", "bad kid", "bad/kid", "bad.kid", "a".repeat(129)}) {
      assertThatThrownBy(() -> minter(kid, 60, privatePem, null, CLOCK))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("signing-key-id");
    }
    for (String kid : new String[] {"a", "A-Z_09", "a".repeat(128)}) {
      assertThat(minter(kid, 60, privatePem, null, CLOCK).mint()).isNotBlank();
    }
  }

  @Test
  @DisplayName("Rejects missing, malformed, PKCS#1, weak, and low-exponent private keys")
  void rejectsInvalidPrivateKeys() {
    String body = Base64.getEncoder().encodeToString(VALID_KEYS.getPrivate().getEncoded());
    assertThatThrownBy(() -> minter(KID, 60, null, null, CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("signing-private-key-pem");
    assertThatThrownBy(() -> minter(KID, 60, "  ", null, CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("signing-private-key-pem");
    assertThatThrownBy(() ->
            minter(
                KID, 60, pem("RSA PRIVATE KEY", VALID_KEYS.getPrivate().getEncoded()), null, CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("PKCS#8");
    assertThatThrownBy(() -> minter(KID, 60, "not-a-pem", null, CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("PKCS#8");
    assertThatThrownBy(() ->
            minter(
                KID,
                60,
                pem("PRIVATE KEY", "not-der".getBytes(StandardCharsets.UTF_8)),
                null,
                CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("invalid")
        .hasMessageNotContaining(body)
        .satisfies(
            ex -> assertThat(String.valueOf(ex)).doesNotContain(body).doesNotContain("not-der"));
    assertThatThrownBy(() -> minter(KID, 60, privatePem(WEAK_KEYS), null, CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("at least 2048 bits");
    assertThatThrownBy(() -> minter(KID, 60, privatePem(LOW_EXPONENT_KEYS), null, CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("exponent");

    assertThat(minter(KID, 60, privatePem(VALID_KEYS).replace("\n", "\\n"), null, CLOCK).mint())
        .isNotBlank();
  }

  @Test
  @DisplayName("Validates optional configured public key syntax, strength, and key-pair match")
  void validatesConfiguredPublicKey() {
    String privatePem = privatePem(VALID_KEYS);
    assertThat(minter(KID, 60, privatePem, publicPem(VALID_KEYS), CLOCK).mint()).isNotBlank();
    assertThat(
            minter(KID, 60, privatePem, publicPem(VALID_KEYS).replace("\n", "\\n"), CLOCK).mint())
        .isNotBlank();
    assertThat(minter(KID, 60, privatePem, "   ", CLOCK).mint()).isNotBlank();

    assertThatThrownBy(() -> minter(KID, 60, privatePem, publicPem(OTHER_KEYS), CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("does not match");
    assertThatThrownBy(() -> minter(KID, 60, privatePem, "not-a-pem", CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("X.509");
    assertThatThrownBy(() ->
            minter(
                KID,
                60,
                privatePem,
                pem("PUBLIC KEY", "not-der".getBytes(StandardCharsets.UTF_8)),
                CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("invalid");
    assertThatThrownBy(() -> minter(KID, 60, privatePem, publicPem(WEAK_KEYS), CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("too weak");
    assertThatThrownBy(() -> minter(KID, 60, privatePem, publicPem(LOW_EXPONENT_KEYS), CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("too weak");
  }

  @Test
  @DisplayName("Error messages do not echo private key material or minted JWTs")
  void errorsNeverLeakKeyMaterial() {
    String validPrivatePem = privatePem(VALID_KEYS);
    String encodedBody =
        validPrivatePem.substring(
            validPrivatePem.indexOf('\n') + 1, validPrivatePem.lastIndexOf('\n'));
    String bodyLine = encodedBody.substring(0, encodedBody.indexOf('\n'));
    assertThatThrownBy(() ->
            new ServiceJwtMinter(
                "bad kid",
                ServiceJwtMinter.SERVICE_ISSUER,
                ServiceJwtMinter.WALLET_AUDIENCE,
                60,
                validPrivatePem,
                null,
                CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .satisfies(ex ->
            assertThat(String.valueOf(ex))
                .doesNotContain(bodyLine)
                .doesNotContain(validPrivatePem));
    String token = minter(KID, 60, validPrivatePem, null, CLOCK).mint();
    assertThat(token).doesNotContain(validPrivatePem);
    assertThat(((RSAPrivateCrtKey) VALID_KEYS.getPrivate()).getPublicExponent())
        .isEqualTo(BigInteger.valueOf(65537));
  }
}
