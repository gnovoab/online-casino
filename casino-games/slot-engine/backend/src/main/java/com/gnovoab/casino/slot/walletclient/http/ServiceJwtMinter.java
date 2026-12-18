package com.gnovoab.casino.slot.walletclient.http;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/**
 * Mints short-lived per-request RS256 Service JWTs for casino internal wallet endpoints (ADR-006
 * D1, architecture §7, ADR-SL-10). Header {@code alg=RS256, typ=service+jwt, kid}; claims {@code
 * iss=sub=slot-engine, aud=casino-wallet-internal, iat/exp, fresh UUID jti}, no {@code crit}.
 * Signing key, issuer, audience and TTL ({@code 1 <= ttlSeconds <= 60}) are validated fail-fast at
 * startup; player JWTs are never involved and key material or minted tokens are never logged.
 */
public final class ServiceJwtMinter {

  public static final String SERVICE_ISSUER = "slot-engine";
  public static final String WALLET_AUDIENCE = "casino-wallet-internal";
  public static final int DEFAULT_TTL_SECONDS = 60;
  public static final int HARD_MAX_TTL_SECONDS = 60;
  public static final int MIN_RSA_BITS = 2048;
  public static final BigInteger MIN_EXPONENT = BigInteger.valueOf(65_537);

  private static final Pattern KID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,128}$");
  private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private final String kid;
  private final String issuer;
  private final String audience;
  private final int ttlSeconds;
  private final RSAPrivateKey privateKey;
  private final Clock clock;

  public ServiceJwtMinter(
      @Nullable String kid,
      @Nullable String issuer,
      @Nullable String audience,
      int ttlSeconds,
      @Nullable String privateKeyPem,
      @Nullable String publicKeyPem,
      Clock clock) {
    this.kid = requireKid(kid);
    this.issuer = requireIssuer(issuer);
    this.audience = requireAudience(audience);
    this.ttlSeconds = requireTtl(ttlSeconds);
    this.privateKey = parseAndValidatePrivateKey(privateKeyPem, publicKeyPem);
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  public String mint() {
    long issuedAt = clock.instant().getEpochSecond();
    long expiresAt = issuedAt + ttlSeconds;
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("alg", "RS256");
    header.put("typ", "service+jwt");
    header.put("kid", kid);
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", issuer);
    claims.put("sub", issuer);
    claims.put("aud", audience);
    claims.put("iat", issuedAt);
    claims.put("exp", expiresAt);
    claims.put("jti", UUID.randomUUID().toString());
    return sign(header, claims);
  }

  public String kid() {
    return kid;
  }

  public String issuer() {
    return issuer;
  }

  public String audience() {
    return audience;
  }

  public int ttlSeconds() {
    return ttlSeconds;
  }

  private String sign(Map<String, Object> header, Map<String, Object> claims) {
    String encodedHeader = encodeJson(header);
    String encodedClaims = encodeJson(claims);
    String signingInput = encodedHeader + "." + encodedClaims;
    try {
      Signature signer = Signature.getInstance("SHA256withRSA");
      signer.initSign(privateKey);
      signer.update(signingInput.getBytes(StandardCharsets.US_ASCII));
      return signingInput + "." + URL_ENCODER.encodeToString(signer.sign());
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("Unable to sign service JWT", ex);
    }
  }

  private static String encodeJson(Map<String, Object> value) {
    return URL_ENCODER.encodeToString(
        MAPPER.writeValueAsString(value).getBytes(StandardCharsets.UTF_8));
  }

  private static String requireKid(@Nullable String kid) {
    if (kid == null || kid.isBlank() || !KID_PATTERN.matcher(kid).matches()) {
      throw new IllegalStateException(
          "slot.wallet.signing-key-id must be a non-blank kid matching ^[A-Za-z0-9_-]{1,128}$");
    }
    return kid;
  }

  private static String requireIssuer(@Nullable String issuer) {
    if (issuer == null || !SERVICE_ISSUER.equals(issuer)) {
      throw new IllegalStateException(
          "slot.wallet.issuer must be exactly '" + SERVICE_ISSUER + "'");
    }
    return issuer;
  }

  private static String requireAudience(@Nullable String audience) {
    if (audience == null || !WALLET_AUDIENCE.equals(audience)) {
      throw new IllegalStateException(
          "slot.wallet.audience must be exactly '" + WALLET_AUDIENCE + "'");
    }
    return audience;
  }

  private static int requireTtl(int ttlSeconds) {
    if (ttlSeconds < 1 || ttlSeconds > HARD_MAX_TTL_SECONDS) {
      throw new IllegalStateException(
          "slot.wallet.jwt-ttl-seconds must be between 1 and " + HARD_MAX_TTL_SECONDS);
    }
    return ttlSeconds;
  }

  static RSAPrivateKey parseAndValidatePrivateKey(
      @Nullable String privateKeyPem, @Nullable String publicKeyPem) {
    RSAPrivateKey privateKey = parsePrivateKey(privateKeyPem);
    if (privateKey.getModulus().bitLength() < MIN_RSA_BITS) {
      throw new IllegalStateException("slot.wallet signing RSA key must be at least 2048 bits");
    }
    if (!(privateKey instanceof RSAPrivateCrtKey crtKey)) {
      throw new IllegalStateException(
          "slot.wallet signing key must be an RSA private key with CRT parameters");
    }
    if (crtKey.getPublicExponent().compareTo(MIN_EXPONENT) < 0) {
      throw new IllegalStateException("slot.wallet signing RSA exponent must be >= 65537");
    }
    verifyKeyPairConsistency(crtKey);
    if (publicKeyPem != null && !publicKeyPem.isBlank()) {
      RSAPublicKey configuredPublicKey = parsePublicKey(publicKeyPem);
      RSAPublicKey derivedPublicKey = derivePublicKey(crtKey);
      if (!configuredPublicKey.getModulus().equals(derivedPublicKey.getModulus())
          || !configuredPublicKey
              .getPublicExponent()
              .equals(derivedPublicKey.getPublicExponent())) {
        throw new IllegalStateException(
            "slot.wallet configured public key does not match the private key");
      }
    }
    return privateKey;
  }

  private static RSAPrivateKey parsePrivateKey(@Nullable String pem) {
    if (pem == null || pem.isBlank()) {
      throw new IllegalStateException(
          "slot.wallet.signing-private-key-pem must be configured with a PKCS#8 RSA private key");
    }
    String normalized = pem.replace("\\n", "\n").trim();
    String begin = "-----BEGIN " + "PRIVATE KEY-----";
    String end = "-----END " + "PRIVATE KEY-----";
    if (!normalized.contains(begin) || !normalized.contains(end)) {
      throw new IllegalStateException(
          "slot.wallet.signing-private-key-pem must be a PKCS#8 PEM (BEGIN PRIVATE KEY)");
    }
    String body =
        normalized
            .substring(normalized.indexOf(begin) + begin.length(), normalized.indexOf(end))
            .replaceAll("\\s", "");
    try {
      byte[] der = Base64.getDecoder().decode(body);
      PrivateKey parsed =
          KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
      if (!(parsed instanceof RSAPrivateKey rsaPrivate)) {
        throw new IllegalStateException("slot.wallet signing key is not an RSA private key");
      }
      return rsaPrivate;
    } catch (GeneralSecurityException | IllegalArgumentException ex) {
      throw new IllegalStateException("slot.wallet signing private key PEM is invalid", ex);
    }
  }

  private static RSAPublicKey parsePublicKey(String pem) {
    String normalized = pem.replace("\\n", "\n").trim();
    String begin = "-----BEGIN " + "PUBLIC KEY-----";
    String end = "-----END " + "PUBLIC KEY-----";
    if (!normalized.contains(begin) || !normalized.contains(end)) {
      throw new IllegalStateException(
          "slot.wallet.signing-public-key-pem must be an X.509 PEM (BEGIN PUBLIC KEY)");
    }
    String body =
        normalized
            .substring(normalized.indexOf(begin) + begin.length(), normalized.indexOf(end))
            .replaceAll("\\s", "");
    try {
      byte[] der = Base64.getDecoder().decode(body);
      PublicKey parsed = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
      if (!(parsed instanceof RSAPublicKey rsaPublic)) {
        throw new IllegalStateException("slot.wallet signing public key is not an RSA key");
      }
      if (rsaPublic.getModulus().bitLength() < MIN_RSA_BITS
          || rsaPublic.getPublicExponent().compareTo(MIN_EXPONENT) < 0) {
        throw new IllegalStateException("slot.wallet signing public key is too weak");
      }
      return rsaPublic;
    } catch (GeneralSecurityException | IllegalArgumentException ex) {
      throw new IllegalStateException("slot.wallet signing public key PEM is invalid", ex);
    }
  }

  private static RSAPublicKey derivePublicKey(RSAPrivateCrtKey crtKey) {
    try {
      return (RSAPublicKey)
          KeyFactory.getInstance("RSA")
              .generatePublic(
                  new RSAPublicKeySpec(crtKey.getModulus(), crtKey.getPublicExponent()));
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("Unable to derive service signing public key", ex);
    }
  }

  private static void verifyKeyPairConsistency(RSAPrivateCrtKey crtKey) {
    RSAPublicKey derived = derivePublicKey(crtKey);
    byte[] challenge = "slot-engine-key-check".getBytes(StandardCharsets.US_ASCII);
    try {
      Signature signer = Signature.getInstance("SHA256withRSA");
      signer.initSign(crtKey);
      signer.update(challenge);
      byte[] signature = signer.sign();
      Signature verifier = Signature.getInstance("SHA256withRSA");
      verifier.initVerify(derived);
      verifier.update(challenge);
      if (!verifier.verify(signature)) {
        throw new IllegalStateException("slot.wallet signing key failed self-verification");
      }
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("slot.wallet signing key failed self-verification", ex);
    }
  }
}
