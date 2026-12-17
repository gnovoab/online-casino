package com.gnovoab.virtualsports.football.sportsbook.support;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/** Runtime-generated RSA keys and JWT helpers for tests (no secrets committed). */
public final class TestKeys {

  private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private TestKeys() {}

  public static KeyPair rsa() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return generator.generateKeyPair();
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  public static Map<String, Object> jwk(KeyPair pair, String kid) {
    var publicKey = (java.security.interfaces.RSAPublicKey) pair.getPublic();
    Map<String, Object> jwk = new LinkedHashMap<>();
    jwk.put("kty", "RSA");
    jwk.put("use", "sig");
    jwk.put("alg", "RS256");
    jwk.put("kid", kid);
    jwk.put("n", B64.encodeToString(unsigned(publicKey.getModulus().toByteArray())));
    jwk.put("e", B64.encodeToString(unsigned(publicKey.getPublicExponent().toByteArray())));
    return jwk;
  }

  public static String jwksJson(Map<String, Object>... jwks) {
    Map<String, Object> root = new LinkedHashMap<>();
    root.put("keys", java.util.List.of(jwks));
    return JSON.writeValueAsString(root);
  }

  public static String sign(
      KeyPair pair,
      String kid,
      @Nullable Map<String, Object> headerOverrides,
      Map<String, Object> payload) {
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("alg", "RS256");
    header.put("typ", "JWT");
    header.put("kid", kid);
    if (headerOverrides != null) {
      header.putAll(headerOverrides);
    }
    String headerPart = B64.encodeToString(JSON.writeValueAsBytes(header));
    String payloadPart = B64.encodeToString(JSON.writeValueAsBytes(payload));
    String signingInput = headerPart + "." + payloadPart;
    try {
      Signature signature = Signature.getInstance("SHA256withRSA");
      signature.initSign(pair.getPrivate());
      signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
      return signingInput + "." + B64.encodeToString(signature.sign());
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  public static Map<String, Object> playerClaims(String sub, long exp) {
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", "https://casino.gnovoab.com");
    claims.put("aud", "casino-api");
    claims.put("sub", sub);
    claims.put("iat", exp - 300);
    claims.put("exp", exp);
    claims.put("jti", java.util.UUID.randomUUID().toString());
    return claims;
  }

  private static byte[] unsigned(byte[] bytes) {
    if (bytes.length > 1 && bytes[0] == 0) {
      byte[] trimmed = new byte[bytes.length - 1];
      System.arraycopy(bytes, 1, trimmed, 0, trimmed.length);
      return trimmed;
    }
    return bytes;
  }
}
