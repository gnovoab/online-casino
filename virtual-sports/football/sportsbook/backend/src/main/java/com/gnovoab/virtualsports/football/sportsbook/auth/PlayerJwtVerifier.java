package com.gnovoab.virtualsports.football.sportsbook.auth;

import com.gnovoab.virtualsports.football.sportsbook.auth.jwks.JwksCache;
import com.gnovoab.virtualsports.football.sportsbook.config.AuthProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Local fail-closed player RS256 JWT verifier. Verifies signature against the cached casino JWKS
 * and validates header/claims contract; never forwards or logs the token.
 */
public class PlayerJwtVerifier {

  private static final Pattern UUID_PATTERN =
      Pattern.compile(
          "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

  private final JwksCache jwksCache;
  private final AuthProperties properties;
  private final Clock clock;
  private final JsonMapper strictMapper = JwtJson.strictMapper();

  public PlayerJwtVerifier(JwksCache jwksCache, AuthProperties properties, Clock clock) {
    this.jwksCache = jwksCache;
    this.properties = properties;
    this.clock = clock;
  }

  public PlayerJwtClaims verify(String token) {
    Instant now = clock.instant();
    validateTokenShape(token);
    String[] parts = token.split("\\.", -1);
    if (parts.length != 3) {
      throw invalid();
    }
    byte[] headerBytes = decodePart(parts[0]);
    byte[] payloadBytes = decodePart(parts[1]);
    byte[] signatureBytes = decodePart(parts[2]);
    if (headerBytes.length == 0 || payloadBytes.length == 0 || signatureBytes.length == 0) {
      throw invalid();
    }
    JsonNode header = parseObject(headerBytes);
    JsonNode payload = parseObject(payloadBytes);
    JwtHeader parsedHeader = validateHeader(header);
    RSAPublicKey key = jwksCache.keyFor(parsedHeader.kid());
    verifySignature(parts[0] + "." + parts[1], signatureBytes, key);
    return validateClaims(payload, now);
  }

  private void validateTokenShape(String token) {
    if (token == null || token.isEmpty()) {
      throw invalid();
    }
    byte[] bytes = token.getBytes(StandardCharsets.UTF_8);
    if (bytes.length > properties.maxTokenBytes()) {
      throw invalid();
    }
    for (int i = 0; i < token.length(); i++) {
      char ch = token.charAt(i);
      if (ch < 0x21 || ch >= 0x7F) {
        throw invalid();
      }
    }
  }

  private byte[] decodePart(String part) {
    if (part.isEmpty()) {
      throw invalid();
    }
    try {
      return Base64.getUrlDecoder().decode(part);
    } catch (IllegalArgumentException ex) {
      throw invalid();
    }
  }

  private JsonNode parseObject(byte[] bytes) {
    try {
      JsonNode node = strictMapper.readTree(bytes);
      if (node == null || !node.isObject()) {
        throw invalid();
      }
      return node;
    } catch (JacksonException ex) {
      throw invalid();
    }
  }

  private JwtHeader validateHeader(JsonNode header) {
    if (header.has("crit")) {
      throw invalid();
    }
    JsonNode alg = header.get("alg");
    if (alg == null || !alg.isString() || !"RS256".equals(alg.asString())) {
      throw invalid();
    }
    JsonNode typ = header.get("typ");
    if (typ != null && (!typ.isString() || !"JWT".equals(typ.asString()))) {
      throw invalid();
    }
    JsonNode kid = header.get("kid");
    if (kid == null || !kid.isString() || kid.asString().isBlank()) {
      throw invalid();
    }
    return new JwtHeader(kid.asString());
  }

  private void verifySignature(String signingInput, byte[] signatureBytes, RSAPublicKey key) {
    try {
      Signature signature = Signature.getInstance("SHA256withRSA");
      signature.initVerify(key);
      signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
      if (!signature.verify(signatureBytes)) {
        throw invalid();
      }
    } catch (GeneralSecurityException ex) {
      throw invalid();
    }
  }

  private PlayerJwtClaims validateClaims(JsonNode payload, Instant now) {
    JsonNode issuer = payload.get("iss");
    if (issuer == null || !issuer.isString() || !properties.issuer().equals(issuer.asString())) {
      throw invalid();
    }
    JsonNode audience = payload.get("aud");
    if (audience == null
        || !audience.isString()
        || !properties.audience().equals(audience.asString())) {
      throw invalid();
    }
    JsonNode subject = payload.get("sub");
    if (subject == null
        || !subject.isString()
        || !UUID_PATTERN.matcher(subject.asString()).matches()) {
      throw invalid();
    }
    UUID playerId;
    try {
      playerId = UUID.fromString(subject.asString());
    } catch (IllegalArgumentException ex) {
      throw invalid();
    }
    long nowEpoch = now.getEpochSecond();
    long skewSeconds = properties.clockSkew().getSeconds();
    JsonNode expNode = payload.get("exp");
    if (expNode == null || !expNode.isIntegralNumber()) {
      throw invalid();
    }
    long exp = expNode.asLong();
    if (exp <= nowEpoch - skewSeconds) {
      throw invalid();
    }
    JsonNode nbfNode = payload.get("nbf");
    if (nbfNode != null) {
      if (!nbfNode.isIntegralNumber()) {
        throw invalid();
      }
      if (nbfNode.asLong() > nowEpoch + skewSeconds) {
        throw invalid();
      }
    }
    JsonNode iatNode = payload.get("iat");
    if (iatNode != null) {
      if (!iatNode.isIntegralNumber()) {
        throw invalid();
      }
      long iat = iatNode.asLong();
      if (iat > nowEpoch + skewSeconds || exp <= iat) {
        throw invalid();
      }
    }
    String jti = null;
    JsonNode jtiNode = payload.get("jti");
    if (jtiNode != null) {
      if (!jtiNode.isString()) {
        throw invalid();
      }
      jti = jtiNode.asString();
    }
    return new PlayerJwtClaims(playerId, jti);
  }

  private static InvalidPlayerTokenException invalid() {
    return new InvalidPlayerTokenException("Invalid player JWT");
  }

  private record JwtHeader(String kid) {}
}
