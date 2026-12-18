package com.gnovoab.casino.slot.auth;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;

/** Strict parser for the casino RSA JWKS document (public keys only, RS256-compatible). */
public final class JwksDocument {

  private static final int MAX_KEYS = 32;
  private static final int MAX_DOCUMENT_BYTES = 65_536;
  private static final BigInteger MIN_MODULUS_BITS = BigInteger.valueOf(2048);
  private static final BigInteger MIN_EXPONENT = BigInteger.valueOf(65_537);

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

  private JwksDocument() {}

  /**
   * Parses a JWKS JSON document into a {@code kid -> RSAPublicKey} map.
   *
   * @throws IllegalArgumentException when the document is malformed or contains no usable key
   */
  public static Map<String, RSAPublicKey> parse(byte[] bytes) {
    if (bytes.length == 0 || bytes.length > MAX_DOCUMENT_BYTES) {
      throw new IllegalArgumentException("JWKS document is empty or too large");
    }
    try (JsonParser parser = FACTORY.createParser(bytes)) {
      JsonToken root = parser.nextToken();
      if (root != JsonToken.START_OBJECT) {
        throw new IllegalArgumentException("JWKS root must be a JSON object");
      }
      Map<String, RSAPublicKey> keys = null;
      while (true) {
        JsonToken token = parser.nextToken();
        if (token == JsonToken.END_OBJECT) {
          break;
        }
        if (token == null) {
          throw new IllegalArgumentException("unexpected end of JWKS document");
        }
        if (token != JsonToken.PROPERTY_NAME) {
          throw new IllegalArgumentException("JWKS root must contain properties");
        }
        String name = parser.currentName();
        if ("keys".equals(name)) {
          if (keys != null) {
            throw new IllegalArgumentException("duplicate keys property in JWKS");
          }
          keys = parseKeys(parser, parser.nextToken());
        } else {
          skipValue(parser, parser.nextToken());
        }
      }
      if (parser.nextToken() != null) {
        throw new IllegalArgumentException("trailing content after JWKS document");
      }
      if (keys == null || keys.isEmpty()) {
        throw new IllegalArgumentException("JWKS document contains no usable RSA keys");
      }
      return Map.copyOf(keys);
    } catch (JacksonException ex) {
      throw new IllegalArgumentException("malformed JWKS JSON", ex);
    }
  }

  private static Map<String, RSAPublicKey> parseKeys(JsonParser parser, JsonToken token)
      throws JacksonException {
    if (token != JsonToken.START_ARRAY) {
      throw new IllegalArgumentException("JWKS keys must be an array");
    }
    Map<String, RSAPublicKey> keys = new LinkedHashMap<>();
    while (true) {
      JsonToken next = parser.nextToken();
      if (next == JsonToken.END_ARRAY) {
        break;
      }
      if (next == null) {
        throw new IllegalArgumentException("unexpected end of JWKS keys array");
      }
      if (next != JsonToken.START_OBJECT) {
        throw new IllegalArgumentException("JWKS key entry must be an object");
      }
      if (keys.size() >= MAX_KEYS) {
        throw new IllegalArgumentException("JWKS contains too many keys");
      }
      KeyFields fields = parseKeyFields(parser);
      if (!fields.usable()) {
        continue;
      }
      RSAPublicKey publicKey = toPublicKey(fields);
      if (keys.put(fields.kid, publicKey) != null) {
        throw new IllegalArgumentException("duplicate kid in JWKS");
      }
    }
    return keys;
  }

  private static KeyFields parseKeyFields(JsonParser parser) throws JacksonException {
    KeyFields fields = new KeyFields();
    while (true) {
      JsonToken token = parser.nextToken();
      if (token == JsonToken.END_OBJECT) {
        break;
      }
      if (token == null) {
        throw new IllegalArgumentException("unexpected end of JWKS key object");
      }
      if (token != JsonToken.PROPERTY_NAME) {
        throw new IllegalArgumentException("JWKS key entry must contain properties");
      }
      String name = parser.currentName();
      JsonToken valueToken = parser.nextToken();
      switch (name) {
        case "kty" -> fields.kty = requireString(parser, valueToken, "kty");
        case "use" -> fields.use = requireString(parser, valueToken, "use");
        case "alg" -> fields.alg = requireString(parser, valueToken, "alg");
        case "kid" -> fields.kid = requireString(parser, valueToken, "kid");
        case "n" -> fields.n = requireString(parser, valueToken, "n");
        case "e" -> fields.e = requireString(parser, valueToken, "e");
        default -> skipValue(parser, valueToken);
      }
    }
    return fields;
  }

  private static String requireString(JsonParser parser, JsonToken token, String field)
      throws JacksonException {
    if (token != JsonToken.VALUE_STRING) {
      throw new IllegalArgumentException("JWKS field '" + field + "' must be a string");
    }
    String value = parser.getText();
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("JWKS field '" + field + "' must not be blank");
    }
    return value;
  }

  private static void skipValue(JsonParser parser, JsonToken token) throws JacksonException {
    if (token == null) {
      throw new IllegalArgumentException("unexpected end of JWKS document");
    }
    if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
      parser.skipChildren();
    }
  }

  private static RSAPublicKey toPublicKey(KeyFields fields) {
    BigInteger modulus = decodeUnsigned(Objects.requireNonNull(fields.n), "n");
    BigInteger exponent = decodeUnsigned(Objects.requireNonNull(fields.e), "e");
    if (modulus.bitLength() < MIN_MODULUS_BITS.intValue()) {
      throw new IllegalArgumentException("JWKS RSA modulus must be at least 2048 bits");
    }
    if (exponent.compareTo(MIN_EXPONENT) < 0) {
      throw new IllegalArgumentException("JWKS RSA exponent must be at least 65537");
    }
    try {
      return (RSAPublicKey)
          KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent));
    } catch (GeneralSecurityException ex) {
      throw new IllegalArgumentException("invalid JWKS RSA public key", ex);
    }
  }

  private static BigInteger decodeUnsigned(String encoded, String field) {
    byte[] bytes;
    try {
      bytes = Base64.getUrlDecoder().decode(encoded);
    } catch (IllegalArgumentException ex) {
      throw new IllegalArgumentException("JWKS field '" + field + "' is not valid base64url", ex);
    }
    if (bytes.length == 0) {
      throw new IllegalArgumentException("JWKS field '" + field + "' must not be empty");
    }
    return new BigInteger(1, bytes);
  }

  private static final class KeyFields {
    private @Nullable String kty;
    private @Nullable String use;
    private @Nullable String alg;
    private @Nullable String kid;
    private @Nullable String n;
    private @Nullable String e;

    private boolean usable() {
      if (kty == null) {
        throw new IllegalArgumentException("JWKS key entry is missing required fields");
      }
      if (!"RSA".equals(kty)) {
        return false;
      }
      if (use != null && !"sig".equals(use)) {
        return false;
      }
      if (alg != null && !"RS256".equals(alg)) {
        return false;
      }
      if (kid == null || n == null || e == null) {
        throw new IllegalArgumentException("JWKS key entry is missing required fields");
      }
      return true;
    }
  }
}
