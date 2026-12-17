package com.gnovoab.casino.shared.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * RS256 JWT service with precomputed JWKS for player access-token public key discovery ({@code GET
 * /.well-known/jwks.json}, ADR-006 D2).
 *
 * <p>Startup computes an immutable {@link JwksResponse} and deterministic {@link #jwksETag} derived
 * from the RFC 7638 JWK thumbprint of the active RSA public key. The same {@code kid} is emitted in
 * the JWS header of every issued access token for seamless key rotation.
 */
@Service
public class JwtService {

  private static final Logger LOG = LoggerFactory.getLogger(JwtService.class);

  private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();
  private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
  private static final String JWK_THUMBPRINT_ALG = "SHA-256";

  private final JwtProperties properties;
  private final Clock clock;
  private final ObjectMapper objectMapper = new ObjectMapper();
  private final PrivateKey privateKey;
  private final PublicKey publicKey;
  private final String kid;
  private final JwksResponse jwksResponse;
  private final String jwksETag;

  public JwtService(JwtProperties properties, Clock clock) {
    this.properties = properties;
    this.clock = clock;
    KeyPair keyPair = loadOrGenerateKeyPair(properties);
    this.privateKey = keyPair.getPrivate();
    this.publicKey = keyPair.getPublic();

    // Compute deterministic RFC 7638 JWK thumbprint as kid (unless overridden by config)
    this.kid = computeKid();
    // Precompute immutable JWKS response and ETag at startup
    this.jwksResponse = buildJwksResponse();
    this.jwksETag = "\"" + kid + "\"";

    // Fail-fast: verify private/public key modulus parity and minimum key strength
    validateKeyPair();
  }

  /**
   * Issues a short-lived RS256 access token for an authenticated player. The JWS header includes
   * {@code "kid"} matching the precomputed JWK thumbprint.
   */
  public String issueAccessToken(UUID playerId, String username) {
    Instant now = clock.instant();
    Instant exp = now.plusSeconds(properties.effectiveAccessTokenTtlSeconds());

    Map<String, Object> header = Map.of("alg", "RS256", "typ", "JWT", "kid", kid);
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", properties.effectiveIssuer());
    claims.put("aud", properties.effectiveAudience());
    claims.put("sub", playerId.toString());
    claims.put("username", username);
    claims.put("iat", now.getEpochSecond());
    claims.put("exp", exp.getEpochSecond());
    claims.put("jti", UUID.randomUUID().toString());

    try {
      String encodedHeader = URL_ENCODER.encodeToString(objectMapper.writeValueAsBytes(header));
      String encodedPayload = URL_ENCODER.encodeToString(objectMapper.writeValueAsBytes(claims));
      String signingInput = encodedHeader + "." + encodedPayload;

      Signature signer = Signature.getInstance("SHA256withRSA");
      signer.initSign(privateKey);
      signer.update(signingInput.getBytes(StandardCharsets.UTF_8));
      String encodedSignature = URL_ENCODER.encodeToString(signer.sign());
      return signingInput + "." + encodedSignature;
    } catch (Exception ex) {
      throw new IllegalStateException("Failed to sign RS256 access token", ex);
    }
  }

  public Optional<AuthenticatedPlayer> verifyAccessToken(String token) {
    String[] parts = token.split("\\.", -1);
    if (parts.length != 3) {
      LOG.debug("verifyAccessToken: token does not have 3 parts");
      return Optional.empty();
    }
    try {
      Map<String, Object> header = objectMapper.readValue(URL_DECODER.decode(parts[0]), MAP_TYPE);
      if (!"RS256".equals(header.get("alg"))) {
        LOG.debug("verifyAccessToken: alg is not RS256: {}", header.get("alg"));
        return Optional.empty();
      }

      String signingInput = parts[0] + "." + parts[1];
      byte[] signatureBytes = URL_DECODER.decode(parts[2]);

      Signature verifier = Signature.getInstance("SHA256withRSA");
      verifier.initVerify(publicKey);
      verifier.update(signingInput.getBytes(StandardCharsets.UTF_8));
      if (!verifier.verify(signatureBytes)) {
        LOG.debug("verifyAccessToken: signature verification failed");
        return Optional.empty();
      }

      Map<String, Object> claims = objectMapper.readValue(URL_DECODER.decode(parts[1]), MAP_TYPE);
      String expectedIssuer = properties.effectiveIssuer();
      String expectedAudience = properties.effectiveAudience();
      String actualIssuer = String.valueOf(claims.get("iss"));
      String actualAudience = String.valueOf(claims.get("aud"));
      if (!expectedIssuer.equals(actualIssuer) || !expectedAudience.equals(actualAudience)) {
        LOG.debug(
            "verifyAccessToken: issuer/audience mismatch. expected: {}/{} actual: {}/{}",
            expectedIssuer,
            expectedAudience,
            actualIssuer,
            actualAudience);
        return Optional.empty();
      }

      Object expObj = claims.get("exp");
      if (!(expObj instanceof Number expNum)) {
        LOG.debug("verifyAccessToken: exp claim missing or not a number: {}", expObj);
        return Optional.empty();
      }
      long nowEpoch = clock.instant().getEpochSecond();
      if (nowEpoch >= expNum.longValue()) {
        LOG.debug(
            "verifyAccessToken: token expired. now: {} exp: {}", nowEpoch, expNum.longValue());
        return Optional.empty();
      }

      Object subObj = claims.get("sub");
      Object usernameObj = claims.get("username");
      if (!(subObj instanceof String sub) || !(usernameObj instanceof String username)) {
        LOG.debug(
            "verifyAccessToken: sub or username missing. sub: {} username: {}",
            subObj,
            usernameObj);
        return Optional.empty();
      }
      return Optional.of(new AuthenticatedPlayer(UUID.fromString(sub), username));
    } catch (Exception ex) {
      LOG.debug("verifyAccessToken: exception during verification", ex);
      return Optional.empty();
    }
  }

  public long accessTokenTtlSeconds() {
    return properties.effectiveAccessTokenTtlSeconds();
  }

  public long refreshTokenTtlDays() {
    return properties.effectiveRefreshTokenTtlDays();
  }

  /** Returns the precomputed immutable JWKS response for {@code GET /.well-known/jwks.json}. */
  public JwksResponse getJwksResponse() {
    return jwksResponse;
  }

  /** Returns the precomputed ETag value (quoted kid) for conditional requests. */
  public String getJwksETag() {
    return jwksETag;
  }

  /** Returns the active key ID (RFC 7638 thumbprint or configured override). */
  public String getKid() {
    return kid;
  }

  private String computeKid() {
    if (properties.keyId() != null && !properties.keyId().isBlank()) {
      return properties.keyId();
    }
    if (!(publicKey instanceof RSAPublicKey rsaPublicKey)) {
      throw new IllegalStateException(
          "Public key is not an RSAPublicKey; cannot compute RFC 7638 thumbprint");
    }
    try {
      // RFC 7638: JWK Thumbprint = Base64URL(SHA-256(canonical JWK))
      // Canonical JWK for RSA: {"e":"...","kty":"RSA","n":"..."} with lexicographic key order
      String n = encodeBase64UrlUnsigned(rsaPublicKey.getModulus());
      String e = encodeBase64UrlUnsigned(rsaPublicKey.getPublicExponent());
      String canonicalJwk = "{\"e\":\"" + e + "\",\"kty\":\"RSA\",\"n\":\"" + n + "\"}";
      MessageDigest digest = MessageDigest.getInstance(JWK_THUMBPRINT_ALG);
      byte[] hash = digest.digest(canonicalJwk.getBytes(StandardCharsets.UTF_8));
      return URL_ENCODER.encodeToString(hash);
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 algorithm not available for JWK thumbprint", ex);
    }
  }

  private JwksResponse buildJwksResponse() {
    if (!(publicKey instanceof RSAPublicKey rsaPublicKey)) {
      throw new IllegalStateException("Public key is not an RSAPublicKey; cannot build JWKS");
    }
    String n = encodeBase64UrlUnsigned(rsaPublicKey.getModulus());
    String e = encodeBase64UrlUnsigned(rsaPublicKey.getPublicExponent());
    RsaJwk jwk = new RsaJwk("RSA", "sig", "RS256", kid, n, e);
    return new JwksResponse(List.of(jwk));
  }

  /**
   * Encodes an unsigned big-endian BigInteger to Base64URL without padding, stripping any leading
   * 0x00 sign byte per RFC 7518 §6.3.1.
   */
  private static String encodeBase64UrlUnsigned(BigInteger value) {
    byte[] bytes = value.toByteArray();
    // Strip leading sign byte if present (positive BigInteger may have 0x00 prefix)
    if (bytes.length > 1 && bytes[0] == 0) {
      byte[] stripped = new byte[bytes.length - 1];
      System.arraycopy(bytes, 1, stripped, 0, stripped.length);
      bytes = stripped;
    }
    return URL_ENCODER.encodeToString(bytes);
  }

  private void validateKeyPair() {
    if (!(privateKey instanceof java.security.interfaces.RSAPrivateKey rsaPrivate)
        || !(publicKey instanceof RSAPublicKey rsaPublic)) {
      throw new IllegalStateException("Key pair must be RSA keys");
    }
    // Modulus parity check
    if (!rsaPrivate.getModulus().equals(rsaPublic.getModulus())) {
      throw new IllegalStateException("Private and public key moduli do not match");
    }
    // Minimum 2048-bit modulus
    if (rsaPublic.getModulus().bitLength() < 2048) {
      throw new IllegalStateException("RSA modulus must be at least 2048 bits");
    }
    // Minimum public exponent 65537 (0x10001)
    if (rsaPublic.getPublicExponent().compareTo(BigInteger.valueOf(65537)) < 0) {
      throw new IllegalStateException("RSA public exponent must be at least 65537");
    }
  }

  private static KeyPair loadOrGenerateKeyPair(JwtProperties props) {
    String privPem = props.privateKeyPem();
    String pubPem = props.publicKeyPem();
    if (privPem != null && !privPem.isBlank() && pubPem != null && !pubPem.isBlank()) {
      try {
        KeyFactory kf = KeyFactory.getInstance("RSA");
        PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(decodePem(privPem)));
        PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(decodePem(pubPem)));
        return new KeyPair(pub, priv);
      } catch (GeneralSecurityException ex) {
        throw new IllegalStateException("Invalid RSA PEM key configuration", ex);
      }
    }
    if (!props.allowEphemeralKeys()) {
      throw new IllegalStateException(
          "JWT_PRIVATE_KEY_PEM and JWT_PUBLIC_KEY_PEM are required outside the dev profile");
    }
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return generator.generateKeyPair();
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("Unable to generate ephemeral RSA key pair", ex);
    }
  }

  private static byte[] decodePem(String pem) {
    String stripped =
        pem.replaceAll("-----BEGIN [A-Z ]+-----", "")
            .replaceAll("-----END [A-Z ]+-----", "")
            .replaceAll("\\s+", "");
    return Base64.getDecoder().decode(stripped);
  }

  /**
   * RFC 7517 RSA public JWK for RS256 JWT signature verification. Never contains private key
   * parameters (d, p, q, dp, dq, qi).
   */
  public record RsaJwk(String kty, String use, String alg, String kid, String n, String e) {}

  /** RFC 7517 JWK Set response containing the active player access-token public key(s). */
  public record JwksResponse(List<RsaJwk> keys) {}
}
