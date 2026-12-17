package com.gnovoab.casino.slot.auth;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;

/**
 * Verifies casino player RS256 JWTs locally against {@link JwksCache}. Requires {@code alg=RS256},
 * {@code typ=JWT}, a present syntactically valid {@code kid}, no {@code crit} header, exact issuer
 * and single-string audience, UUID {@code sub}, and {@code exp}/{@code nbf} against the injected
 * {@link Clock} with zero leeway.
 */
public final class JwksPlayerJwtVerifier implements PlayerJwtVerifier {

  private static final int MAX_HEADER_BYTES = 8_192;
  private static final int MAX_PAYLOAD_BYTES = 16_384;
  private static final int MAX_SIGNATURE_BYTES = 1_024;
  private static final Pattern KID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,128}$");
  private static final Pattern UUID_PATTERN =
      Pattern.compile(
          "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

  private static final JsonFactory FACTORY =
      JsonFactory.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .streamReadConstraints(
              StreamReadConstraints.builder()
                  .maxNestingDepth(16)
                  .maxStringLength(16_384)
                  .maxNumberLength(64)
                  .maxNameLength(256)
                  .build())
          .build();

  private final JwksCache jwksCache;
  private final Clock clock;
  private final String issuer;
  private final String audience;
  private final int maxTokenLength;

  public JwksPlayerJwtVerifier(
      JwksCache jwksCache, Clock clock, String issuer, String audience, int maxTokenLength) {
    if (issuer.isBlank()) {
      throw new IllegalArgumentException("issuer must not be blank");
    }
    if (audience.isBlank()) {
      throw new IllegalArgumentException("audience must not be blank");
    }
    if (maxTokenLength <= 0) {
      throw new IllegalArgumentException("maxTokenLength must be positive");
    }
    this.jwksCache = jwksCache;
    this.clock = clock;
    this.issuer = issuer;
    this.audience = audience;
    this.maxTokenLength = maxTokenLength;
  }

  @Override
  public PlayerVerificationResult verify(String token) {
    if (!syntacticallyValidCompactJws(token)) {
      return PlayerVerificationResult.Rejected.INSTANCE;
    }
    String[] parts = token.split("\\.", -1);
    Header header;
    try {
      header = parseHeader(decodeSegment(parts[0], MAX_HEADER_BYTES));
    } catch (IllegalArgumentException ex) {
      return PlayerVerificationResult.Rejected.INSTANCE;
    }
    JwksKeyLookup lookup = jwksCache.lookup(header.kid);
    if (lookup instanceof JwksKeyLookup.Unavailable) {
      return PlayerVerificationResult.Unavailable.INSTANCE;
    }
    if (!(lookup instanceof JwksKeyLookup.Found found)) {
      return PlayerVerificationResult.Rejected.INSTANCE;
    }
    if (!verifySignature(found.publicKey(), parts[0] + "." + parts[1], parts[2])) {
      return PlayerVerificationResult.Rejected.INSTANCE;
    }
    try {
      UUID playerId = parseAndValidateClaims(decodeSegment(parts[1], MAX_PAYLOAD_BYTES));
      return new PlayerVerificationResult.Verified(new PlayerPrincipal(playerId));
    } catch (IllegalArgumentException ex) {
      return PlayerVerificationResult.Rejected.INSTANCE;
    }
  }

  private boolean syntacticallyValidCompactJws(String token) {
    if (token.isEmpty() || token.length() > maxTokenLength) {
      return false;
    }
    int firstDot = token.indexOf('.');
    if (firstDot <= 0) {
      return false;
    }
    int secondDot = token.indexOf('.', firstDot + 1);
    if (secondDot <= firstDot + 1 || secondDot == token.length() - 1) {
      return false;
    }
    if (token.indexOf('.', secondDot + 1) >= 0) {
      return false;
    }
    for (int i = 0; i < token.length(); i++) {
      char ch = token.charAt(i);
      boolean base64Url =
          (ch >= 'A' && ch <= 'Z')
              || (ch >= 'a' && ch <= 'z')
              || (ch >= '0' && ch <= '9')
              || ch == '-'
              || ch == '_';
      if (!base64Url && ch != '.') {
        return false;
      }
    }
    return true;
  }

  private static byte[] decodeSegment(String segment, int maxBytes) {
    byte[] decoded;
    try {
      decoded = Base64.getUrlDecoder().decode(segment);
    } catch (IllegalArgumentException ex) {
      throw new IllegalArgumentException("invalid base64url segment", ex);
    }
    if (decoded.length == 0 || decoded.length > maxBytes) {
      throw new IllegalArgumentException("segment is empty or too large");
    }
    return decoded;
  }

  private static Header parseHeader(byte[] bytes) {
    try (JsonParser parser = FACTORY.createParser(bytes)) {
      if (parser.nextToken() != JsonToken.START_OBJECT) {
        throw new IllegalArgumentException("JWT header must be an object");
      }
      String alg = null;
      String typ = null;
      String kid = null;
      while (true) {
        JsonToken token = parser.nextToken();
        if (token == JsonToken.END_OBJECT) {
          break;
        }
        if (token != JsonToken.PROPERTY_NAME) {
          throw new IllegalArgumentException("invalid JWT header");
        }
        String name = parser.currentName();
        JsonToken valueToken = parser.nextToken();
        if ("crit".equals(name)) {
          throw new IllegalArgumentException("crit header is not accepted");
        }
        if ("alg".equals(name)) {
          alg = requireString(parser, valueToken);
        } else if ("typ".equals(name)) {
          typ = requireString(parser, valueToken);
        } else if ("kid".equals(name)) {
          kid = requireString(parser, valueToken);
        } else {
          skipValue(parser, valueToken);
        }
      }
      if (parser.nextToken() != null) {
        throw new IllegalArgumentException("trailing content in JWT header");
      }
      if (!"RS256".equals(alg)
          || !"JWT".equals(typ)
          || kid == null
          || !KID_PATTERN.matcher(kid).matches()) {
        throw new IllegalArgumentException("unsupported or missing JWT header fields");
      }
      return new Header(kid);
    } catch (JacksonException ex) {
      throw new IllegalArgumentException("malformed JWT header", ex);
    }
  }

  private static String requireString(JsonParser parser, JsonToken token) throws JacksonException {
    if (token != JsonToken.VALUE_STRING) {
      throw new IllegalArgumentException("JWT header field must be a string");
    }
    String value = parser.getText();
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("JWT header field must not be blank");
    }
    return value;
  }

  private static void skipValue(JsonParser parser, JsonToken token) throws JacksonException {
    if (token == null) {
      throw new IllegalArgumentException("unexpected end of JSON document");
    }
    if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
      parser.skipChildren();
    }
  }

  private static boolean verifySignature(RSAPublicKey publicKey, String signingInput, String sig) {
    try {
      byte[] signatureBytes = decodeSegment(sig, MAX_SIGNATURE_BYTES);
      Signature verifier = Signature.getInstance("SHA256withRSA");
      verifier.initVerify(publicKey);
      verifier.update(signingInput.getBytes(StandardCharsets.US_ASCII));
      return verifier.verify(signatureBytes);
    } catch (GeneralSecurityException | IllegalArgumentException ex) {
      return false;
    }
  }

  private UUID parseAndValidateClaims(byte[] bytes) {
    try (JsonParser parser = FACTORY.createParser(bytes)) {
      if (parser.nextToken() != JsonToken.START_OBJECT) {
        throw new IllegalArgumentException("JWT payload must be an object");
      }
      @Nullable String iss = null;
      @Nullable String aud = null;
      @Nullable String sub = null;
      @Nullable Long exp = null;
      @Nullable Long nbf = null;
      while (true) {
        JsonToken token = parser.nextToken();
        if (token == JsonToken.END_OBJECT) {
          break;
        }
        if (token != JsonToken.PROPERTY_NAME) {
          throw new IllegalArgumentException("invalid JWT payload");
        }
        String name = parser.currentName();
        JsonToken valueToken = parser.nextToken();
        switch (name) {
          case "iss" -> iss = requireClaimString(parser, valueToken);
          case "aud" -> aud = requireClaimString(parser, valueToken);
          case "sub" -> sub = requireClaimString(parser, valueToken);
          case "exp" -> exp = requireEpochLong(parser, valueToken);
          case "nbf" -> nbf = requireEpochLong(parser, valueToken);
          default -> skipValue(parser, valueToken);
        }
      }
      if (parser.nextToken() != null) {
        throw new IllegalArgumentException("trailing content in JWT payload");
      }
      if (!issuer.equals(iss) || !audience.equals(aud) || sub == null || exp == null) {
        throw new IllegalArgumentException("invalid JWT claims");
      }
      if (!UUID_PATTERN.matcher(sub).matches()) {
        throw new IllegalArgumentException("JWT sub must be a UUID");
      }
      long nowEpoch = clock.instant().getEpochSecond();
      if (nowEpoch >= exp) {
        throw new IllegalArgumentException("JWT is expired");
      }
      if (nbf != null && nowEpoch < nbf) {
        throw new IllegalArgumentException("JWT is not yet valid");
      }
      return UUID.fromString(sub);
    } catch (JacksonException ex) {
      throw new IllegalArgumentException("malformed JWT payload", ex);
    }
  }

  private static String requireClaimString(JsonParser parser, JsonToken token)
      throws JacksonException {
    if (token != JsonToken.VALUE_STRING) {
      throw new IllegalArgumentException("JWT claim must be a string");
    }
    String value = parser.getText();
    if (value == null) {
      throw new IllegalArgumentException("JWT claim must not be null");
    }
    return value;
  }

  private static long requireEpochLong(JsonParser parser, JsonToken token) throws JacksonException {
    if (token != JsonToken.VALUE_NUMBER_INT) {
      throw new IllegalArgumentException("JWT time claim must be an integer");
    }
    try {
      return Long.parseLong(parser.getText());
    } catch (NumberFormatException ex) {
      throw new IllegalArgumentException("JWT time claim out of range", ex);
    }
  }

  private record Header(String kid) {}
}
