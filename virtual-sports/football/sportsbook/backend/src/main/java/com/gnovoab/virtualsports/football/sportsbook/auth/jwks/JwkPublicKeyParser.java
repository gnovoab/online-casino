package com.gnovoab.virtualsports.football.sportsbook.auth.jwks;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** Parses one RFC 7517 RSA public JWK into an {@link RSAPublicKey}. */
public final class JwkPublicKeyParser {

  private static final int MIN_MODULUS_BITS = 2048;

  private JwkPublicKeyParser() {}

  public static @Nullable ParsedJwk parse(JsonNode jwk) {
    if (!jwk.isObject()) {
      return null;
    }
    String kty = text(jwk, "kty");
    String kid = text(jwk, "kid");
    String n = text(jwk, "n");
    String e = text(jwk, "e");
    if (!"RSA".equals(kty) || kid == null || kid.isBlank() || n == null || e == null) {
      return null;
    }
    String use = text(jwk, "use");
    if (use != null && !"sig".equals(use)) {
      return null;
    }
    String alg = text(jwk, "alg");
    if (alg != null && !"RS256".equals(alg)) {
      return null;
    }
    try {
      BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode(n));
      BigInteger exponent = new BigInteger(1, Base64.getUrlDecoder().decode(e));
      if (modulus.bitLength() < MIN_MODULUS_BITS || exponent.compareTo(BigInteger.ONE) <= 0) {
        return null;
      }
      RSAPublicKey key =
          (RSAPublicKey)
              KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent));
      return new ParsedJwk(kid, key);
    } catch (IllegalArgumentException | GeneralSecurityException ex) {
      return null;
    }
  }

  private static @Nullable String text(JsonNode node, String field) {
    JsonNode value = node.get(field);
    return value != null && value.isString() ? value.asString() : null;
  }

  public record ParsedJwk(String kid, RSAPublicKey key) {}
}
