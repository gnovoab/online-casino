package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAKeyGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("JwtService JWKS, kid Thumbprint & Key Validation Tests (AC-WG-13, TM-L1)")
class JwtServiceJwksTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-16T10:00:00Z"), ZoneOffset.UTC);

  private final ObjectMapper objectMapper = new ObjectMapper();

  @Test
  @DisplayName("Ephemeral keys expose an RFC 7517 RSA public JWK with matching RFC 7638 kid")
  void jwksContainsRfc7517RsaPublicJwkWithDeterministicKid() throws Exception {
    JwtService service =
        new JwtService(new JwtProperties(null, null, 0, 0, null, null, true, null), CLOCK);

    JwksResponse jwks = service.getJwksResponse();
    assertThat(jwks.keys()).hasSize(1);
    RsaJwk jwk = jwks.keys().getFirst();
    assertThat(jwk.kty()).isEqualTo("RSA");
    assertThat(jwk.use()).isEqualTo("sig");
    assertThat(jwk.alg()).isEqualTo("RS256");
    assertThat(jwk.kid()).isEqualTo(service.getKid());
    assertThat(service.getJwksETag()).isEqualTo("\"" + jwk.kid() + "\"");
    assertThat(jwk.kid()).matches("^[A-Za-z0-9_-]{43}$");

    String canonical = "{\"e\":\"" + jwk.e() + "\",\"kty\":\"RSA\",\"n\":\"" + jwk.n() + "\"}";
    String expectedKid =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
    assertThat(jwk.kid()).isEqualTo(expectedKid);

    assertThat(jwk.e()).isEqualTo("AQAB");
    byte[] modulus = Base64.getUrlDecoder().decode(jwk.n());
    assertThat(modulus).hasSize(256);
    assertThat(modulus[0] & 0x80).isNotZero();
  }

  @Test
  @DisplayName("RsaJwk strips the leading 0x00 sign byte and exposes only public fields")
  void rsaJwkStripsLeadingSignByteAndHasNoPrivateFields() throws Exception {
    KeyPair pair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
    RSAPublicKey publicKey = (RSAPublicKey) pair.getPublic();
    RsaJwk jwk = RsaJwk.fromPublicKey(publicKey, "kid-1");

    byte[] unsignedModulus = unsignedBytes(publicKey.getModulus());
    byte[] encodedModulus = Base64.getUrlDecoder().decode(jwk.n());
    assertThat(encodedModulus).isEqualTo(unsignedModulus);
    assertThat(encodedModulus[0]).isNotEqualTo((byte) 0);
    assertThat(Base64.getUrlDecoder().decode(jwk.e()))
        .isEqualTo(unsignedBytes(publicKey.getPublicExponent()));

    assertThat(RsaJwk.class.getRecordComponents())
        .extracting(java.lang.reflect.RecordComponent::getName)
        .containsExactly("kty", "use", "alg", "kid", "n", "e");
    JsonNode serialized = objectMapper.readTree(objectMapper.writeValueAsString(jwk));
    java.util.List<String> fieldNames = new java.util.ArrayList<>();
    serialized.fieldNames().forEachRemaining(fieldNames::add);
    assertThat(fieldNames).containsExactlyInAnyOrder("kty", "use", "alg", "kid", "n", "e");
  }

  @Test
  @DisplayName("Issued access token carries kid header and remains verifiable by verifyAccessToken")
  void accessTokenContainsKidHeaderAndVerifies() throws Exception {
    JwtService service =
        new JwtService(new JwtProperties(null, null, 0, 0, null, null, true, null), CLOCK);
    UUID playerId = UUID.randomUUID();

    String token = service.issueAccessToken(playerId, "lucky_player");
    String[] parts = token.split("\\.");
    JsonNode header = objectMapper.readTree(Base64.getUrlDecoder().decode(parts[0]));
    JsonNode claims = objectMapper.readTree(Base64.getUrlDecoder().decode(parts[1]));

    assertThat(header.get("alg").asText()).isEqualTo("RS256");
    assertThat(header.get("typ").asText()).isEqualTo("JWT");
    assertThat(header.get("kid").asText()).isEqualTo(service.getKid());
    assertThat(claims.get("sub").asText()).isEqualTo(playerId.toString());
    assertThat(service.verifyAccessToken(token))
        .contains(new AuthenticatedPlayer(playerId, "lucky_player"));

    RsaJwk jwk = service.getJwksResponse().keys().getFirst();
    BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode(jwk.n()));
    BigInteger exponent = new BigInteger(1, Base64.getUrlDecoder().decode(jwk.e()));
    java.security.KeyFactory factory = java.security.KeyFactory.getInstance("RSA");
    var publicKey =
        factory.generatePublic(new java.security.spec.RSAPublicKeySpec(modulus, exponent));
    Signature verifier = Signature.getInstance("SHA256withRSA");
    verifier.initVerify(publicKey);
    verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.UTF_8));
    assertThat(verifier.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
  }

  @Test
  @DisplayName("Configured key-id overrides the computed thumbprint")
  void configuredKeyIdOverridesThumbprint() {
    JwtService service =
        new JwtService(
            new JwtProperties(null, null, 0, 0, null, null, true, "configured-kid"), CLOCK);

    assertThat(service.getKid()).isEqualTo("configured-kid");
    assertThat(service.getJwksResponse().keys().getFirst().kid()).isEqualTo("configured-kid");
    assertThat(service.getJwksETag()).isEqualTo("\"configured-kid\"");
  }

  @Test
  @DisplayName("Fails fast when configured key-id contains invalid characters")
  void invalidConfiguredKeyIdFailsFast() {
    JwtProperties props = new JwtProperties(null, null, 0, 0, null, null, true, "bad\"kid,value");

    assertThatThrownBy(() -> new JwtService(props, CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("key id");
  }

  @Test
  @DisplayName("Fails fast when private and public RSA moduli do not match")
  void mismatchedKeyPairModuliFailFast() throws Exception {
    KeyPair privatePair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
    KeyPair publicPair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
    JwtProperties props =
        new JwtProperties(
            null,
            null,
            0,
            0,
            pem("PRIVATE KEY", privatePair.getPrivate().getEncoded()),
            pem("PUBLIC KEY", publicPair.getPublic().getEncoded()),
            false,
            null);

    assertThatThrownBy(() -> new JwtService(props, CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("moduli do not match");
  }

  @Test
  @DisplayName("Fails fast when RSA modulus is below 2048 bits")
  void weakModulusFailsFast() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(1024);
    KeyPair pair = generator.generateKeyPair();
    JwtProperties props =
        new JwtProperties(
            null,
            null,
            0,
            0,
            pem("PRIVATE KEY", pair.getPrivate().getEncoded()),
            pem("PUBLIC KEY", pair.getPublic().getEncoded()),
            false,
            null);

    assertThatThrownBy(() -> new JwtService(props, CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("at least 2048 bits");
  }

  @Test
  @DisplayName("Fails fast when RSA public exponent is below 65537")
  void weakExponentFailsFast() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(new RSAKeyGenParameterSpec(2048, BigInteger.valueOf(3)));
    KeyPair pair = generator.generateKeyPair();
    JwtProperties props =
        new JwtProperties(
            null,
            null,
            0,
            0,
            pem("PRIVATE KEY", pair.getPrivate().getEncoded()),
            pem("PUBLIC KEY", pair.getPublic().getEncoded()),
            false,
            null);

    assertThatThrownBy(() -> new JwtService(props, CLOCK))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("at least 65537");
  }

  private static byte[] unsignedBytes(BigInteger value) {
    byte[] bytes = value.toByteArray();
    if (bytes.length > 1 && bytes[0] == 0) {
      byte[] stripped = new byte[bytes.length - 1];
      System.arraycopy(bytes, 1, stripped, 0, stripped.length);
      return stripped;
    }
    return bytes;
  }

  private static String pem(String type, byte[] der) {
    return "-----BEGIN "
        + type
        + "-----\n"
        + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der)
        + "\n-----END "
        + type
        + "-----";
  }
}
