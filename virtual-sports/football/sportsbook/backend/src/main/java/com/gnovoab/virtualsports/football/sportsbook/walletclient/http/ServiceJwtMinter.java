package com.gnovoab.virtualsports.football.sportsbook.walletclient.http;

import com.gnovoab.virtualsports.football.sportsbook.config.WalletProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/**
 * Mints short-lived per-service RS256 Service JWTs for virtual-football to the casino internal
 * wallet (ADR-006 D1 / ADR-007 D3). The private key is never logged.
 */
public class ServiceJwtMinter {

  private static final Base64.Encoder BASE64_URL = Base64.getUrlEncoder().withoutPadding();

  private final RSAPrivateKey privateKey;
  private final String issuer;
  private final String subject;
  private final String audience;
  private final String kid;
  private final long ttlSeconds;
  private final Clock clock;
  private final JsonMapper jsonMapper;

  public ServiceJwtMinter(
      RSAPrivateKey privateKey,
      WalletProperties.ServiceJwt properties,
      Clock clock,
      JsonMapper jsonMapper) {
    if (privateKey.getModulus().bitLength() < 2048) {
      throw new IllegalArgumentException("Service JWT private key must be at least 2048 bits");
    }
    this.privateKey = privateKey;
    this.issuer = properties.issuer();
    this.subject = properties.subject();
    this.audience = properties.audience();
    this.kid = properties.kid();
    this.ttlSeconds = properties.ttl().toSeconds();
    this.clock = clock;
    this.jsonMapper = jsonMapper;
  }

  /** Mints a fresh Service JWT with new UUID jti and exp = iat + configured TTL. */
  public String mint() {
    return mintAt(clock.instant());
  }

  public String mintAt(Instant now) {
    long issuedAt = now.getEpochSecond();
    long expiresAt = issuedAt + ttlSeconds;
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("alg", "RS256");
    header.put("typ", "service+jwt");
    header.put("kid", kid);
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("iss", issuer);
    payload.put("sub", subject);
    payload.put("aud", audience);
    payload.put("iat", issuedAt);
    payload.put("exp", expiresAt);
    payload.put("jti", UUID.randomUUID().toString());
    String headerPart = BASE64_URL.encodeToString(jsonMapper.writeValueAsBytes(header));
    String payloadPart = BASE64_URL.encodeToString(jsonMapper.writeValueAsBytes(payload));
    String signingInput = headerPart + "." + payloadPart;
    try {
      Signature signature = Signature.getInstance("SHA256withRSA");
      signature.initSign(privateKey);
      signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
      return signingInput + "." + BASE64_URL.encodeToString(signature.sign());
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("Unable to sign Service JWT", ex);
    }
  }

  /** Parses a PKCS#8 PEM or base64 DER RSA private key; rejects non-RSA or small keys. */
  public static RSAPrivateKey parsePrivateKey(String keyMaterial) {
    if (keyMaterial == null || keyMaterial.isBlank()) {
      throw new IllegalArgumentException("Service JWT private key is missing");
    }
    String normalized =
        keyMaterial
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replaceAll("\\s", "");
    byte[] der;
    try {
      der = Base64.getDecoder().decode(normalized);
    } catch (IllegalArgumentException ex) {
      throw new IllegalArgumentException("Service JWT private key is not valid base64", ex);
    }
    try {
      var key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
      if (!(key instanceof RSAPrivateKey rsaPrivateKey)) {
        throw new IllegalArgumentException("Service JWT private key must be RSA");
      }
      if (rsaPrivateKey.getModulus().bitLength() < 2048) {
        throw new IllegalArgumentException("Service JWT private key must be at least 2048 bits");
      }
      return rsaPrivateKey;
    } catch (GeneralSecurityException ex) {
      throw new IllegalArgumentException("Service JWT private key is not a valid PKCS#8 key", ex);
    }
  }
}
