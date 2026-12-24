package com.gnovoab.virtualsports.football.engine.snapshot.security;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Strict local verifier for per-reader RS256 Snapshot Service JWTs (ADR-FB-05). All checks are
 * fail-closed: <=4096 bytes, no whitespace/control chars, strict duplicate-detecting JSON, RS256,
 * typ JWT/service+jwt, required kid mapped to a configured >=2048-bit RSA public key, no crit,
 * iss=sub reader id, single-string aud, integer iat/exp/nbf, exp>iat, exp-iat<=max TTL, UUID jti,
 * and SNAPSHOT_READER in the {@code scope} or {@code roles} claim.
 */
public final class SnapshotReaderVerifier {

  public static final String SNAPSHOT_READER_SCOPE = "SNAPSHOT_READER";
  private static final int MAX_TOKEN_BYTES = 4096;
  private static final Pattern TOKEN_PATTERN =
      Pattern.compile("^[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+$");
  private static final Pattern UUID_PATTERN =
      Pattern.compile(
          "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
  private static final Pattern WHITESPACE_OR_CONTROL = Pattern.compile("[\\s\\p{Cntrl}]");

  private final SnapshotProperties properties;
  private final Map<String, ReaderKeySet> readers;
  private final Clock clock;
  private final JsonMapper strictMapper;

  public SnapshotReaderVerifier(SnapshotProperties properties, Clock clock) {
    this.properties = properties;
    this.readers = SnapshotReaderKeyLoader.load(properties);
    this.clock = clock;
    this.strictMapper =
        JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
  }

  public VerificationResult verify(@Nullable String authorizationHeader) {
    try {
      return verifyInternal(authorizationHeader);
    } catch (RuntimeException ex) {
      return VerificationResult.unauthorized();
    }
  }

  private VerificationResult verifyInternal(@Nullable String authorizationHeader) {
    if (!properties.enabled()) {
      return VerificationResult.unauthorized();
    }
    if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) {
      return VerificationResult.unauthorized();
    }
    String token = authorizationHeader.substring("Bearer ".length());
    if (!isValidCompactToken(token)) {
      return VerificationResult.unauthorized();
    }
    String[] parts = token.split("\\.", -1);
    byte[] headerBytes = decodeBase64Url(parts[0]);
    byte[] payloadBytes = decodeBase64Url(parts[1]);
    byte[] signatureBytes = decodeBase64Url(parts[2]);
    if (headerBytes == null || payloadBytes == null || signatureBytes == null) {
      return VerificationResult.unauthorized();
    }
    JsonNode header = parseJsonObject(headerBytes);
    JsonNode claims = parseJsonObject(payloadBytes);
    if (header == null || claims == null) {
      return VerificationResult.unauthorized();
    }
    JwsHeader jwsHeader = validateHeader(header);
    if (jwsHeader == null) {
      return VerificationResult.unauthorized();
    }
    String issuer = textClaim(claims, "iss");
    if (issuer == null) {
      return VerificationResult.unauthorized();
    }
    ReaderKeySet reader = readers.get(issuer);
    if (reader == null) {
      return VerificationResult.unauthorized();
    }
    RSAPublicKey key = reader.publicKeys().get(jwsHeader.kid());
    if (key == null) {
      return VerificationResult.unauthorized();
    }
    String signingInput = parts[0] + "." + parts[1];
    if (!verifySignature(key, signingInput, signatureBytes)) {
      return VerificationResult.unauthorized();
    }
    if (!validateClaims(claims, issuer)) {
      return VerificationResult.unauthorized();
    }
    // Checked only after authentication so that reader state is not observable without the key.
    if (!reader.enabled()) {
      return VerificationResult.forbidden();
    }
    if (!hasSnapshotReaderScope(claims)) {
      return VerificationResult.forbidden();
    }
    return VerificationResult.authenticated(issuer, textClaim(claims, "jti"));
  }

  private static boolean isValidCompactToken(String token) {
    if (token.isEmpty()) {
      return false;
    }
    if (token.getBytes(StandardCharsets.UTF_8).length > MAX_TOKEN_BYTES) {
      return false;
    }
    if (WHITESPACE_OR_CONTROL.matcher(token).find()) {
      return false;
    }
    return TOKEN_PATTERN.matcher(token).matches();
  }

  private static byte @Nullable [] decodeBase64Url(String segment) {
    try {
      return Base64.getUrlDecoder().decode(segment);
    } catch (IllegalArgumentException ex) {
      return null;
    }
  }

  private @Nullable JsonNode parseJsonObject(byte[] jsonBytes) {
    String json;
    try {
      json =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(jsonBytes))
              .toString();
    } catch (CharacterCodingException ex) {
      return null;
    }
    JsonNode node;
    try {
      node = strictMapper.readTree(json);
    } catch (RuntimeException ex) {
      return null;
    }
    if (node == null || !node.isObject()) {
      return null;
    }
    return node;
  }

  private static @Nullable JwsHeader validateHeader(JsonNode header) {
    if (header.has("crit")) {
      return null;
    }
    String alg = textClaim(header, "alg");
    if (alg == null || !"RS256".equals(alg)) {
      return null;
    }
    String typ = textClaim(header, "typ");
    if (typ == null || (!"JWT".equals(typ) && !"service+jwt".equals(typ))) {
      return null;
    }
    String kid = textClaim(header, "kid");
    if (kid == null || kid.isBlank()) {
      return null;
    }
    return new JwsHeader(alg, typ, kid);
  }

  private boolean validateClaims(JsonNode claims, String issuer) {
    String subject = textClaim(claims, "sub");
    if (subject == null || !issuer.equals(subject)) {
      return false;
    }
    JsonNode aud = claims.get("aud");
    if (aud == null || !aud.isString() || !properties.audience().equals(aud.stringValue())) {
      return false;
    }
    Long iat = longClaim(claims, "iat");
    Long exp = longClaim(claims, "exp");
    if (iat == null || exp == null) {
      return false;
    }
    if (exp <= iat) {
      return false;
    }
    long ttl;
    try {
      ttl = Math.subtractExact(exp, iat);
    } catch (ArithmeticException ex) {
      return false;
    }
    if (ttl > properties.maxTokenTtlSeconds()) {
      return false;
    }
    Instant now = clock.instant();
    long skew = properties.clockSkewSeconds();
    Instant skewedNow = now.plusSeconds(skew);
    if (Instant.ofEpochSecond(iat).isAfter(skewedNow)) {
      return false;
    }
    if (!now.isBefore(Instant.ofEpochSecond(exp).plusSeconds(skew))) {
      return false;
    }
    if (claims.has("nbf")) {
      Long nbf = longClaim(claims, "nbf");
      if (nbf == null || skewedNow.isBefore(Instant.ofEpochSecond(nbf))) {
        return false;
      }
    }
    String jti = textClaim(claims, "jti");
    return jti != null && UUID_PATTERN.matcher(jti).matches();
  }

  private static boolean hasSnapshotReaderScope(JsonNode claims) {
    return containsScope(claims.get("scope")) || containsScope(claims.get("roles"));
  }

  private static boolean containsScope(@Nullable JsonNode claim) {
    if (claim == null) {
      return false;
    }
    if (claim.isString()) {
      return containsWhitespaceToken(claim.stringValue(), SNAPSHOT_READER_SCOPE);
    }
    if (claim.isArray()) {
      for (JsonNode item : claim) {
        if (item.isString() && SNAPSHOT_READER_SCOPE.equals(item.stringValue())) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean containsWhitespaceToken(String value, String expected) {
    int start = -1;
    for (int index = 0; index <= value.length(); index++) {
      boolean atBoundary = index == value.length() || Character.isWhitespace(value.charAt(index));
      if (!atBoundary && start < 0) {
        start = index;
      } else if (atBoundary && start >= 0) {
        if (expected.equals(value.substring(start, index))) {
          return true;
        }
        start = -1;
      }
    }
    return false;
  }

  private static @Nullable String textClaim(JsonNode node, String name) {
    JsonNode value = node.get(name);
    if (value == null || !value.isString()) {
      return null;
    }
    return value.stringValue();
  }

  private static @Nullable Long longClaim(JsonNode node, String name) {
    JsonNode value = node.get(name);
    if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
      return null;
    }
    return value.longValue();
  }

  private static boolean verifySignature(
      RSAPublicKey key, String signingInput, byte[] signatureBytes) {
    try {
      Signature signature = Signature.getInstance("SHA256withRSA");
      signature.initVerify(key);
      signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
      return signature.verify(signatureBytes);
    } catch (GeneralSecurityException | RuntimeException ex) {
      return false;
    }
  }

  public record ReaderKeySet(boolean enabled, Map<String, RSAPublicKey> publicKeys) {
    public ReaderKeySet {
      publicKeys = Map.copyOf(publicKeys);
    }
  }

  private record JwsHeader(String alg, String typ, String kid) {}

  public enum Status {
    AUTHENTICATED,
    UNAUTHORIZED,
    FORBIDDEN
  }

  public record VerificationResult(Status status, @Nullable String readerId, @Nullable String jti) {

    public static VerificationResult unauthorized() {
      return new VerificationResult(Status.UNAUTHORIZED, null, null);
    }

    public static VerificationResult forbidden() {
      return new VerificationResult(Status.FORBIDDEN, null, null);
    }

    public static VerificationResult authenticated(String readerId, @Nullable String jti) {
      return new VerificationResult(Status.AUTHENTICATED, readerId, jti);
    }
  }
}
