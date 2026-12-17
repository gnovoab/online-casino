package com.gnovoab.virtualsports.football.engine.testsupport;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Base64;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/** Generates test RSA keypairs, PEM public keys, and signed compact RS256 JWTs. */
public final class JwtTestSupport {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

  private JwtTestSupport() {}

  public static KeyPair rsaKeyPair() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return generator.generateKeyPair();
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("RSA keypair generation failed", ex);
    }
  }

  public static KeyPair rsaKeyPair(int bits) {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(bits);
      return generator.generateKeyPair();
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("RSA keypair generation failed", ex);
    }
  }

  public static String pemPublicKey(PublicKey key) {
    String base64 =
        Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
            .encodeToString(key.getEncoded());
    return "-----BEGIN PUBLIC KEY-----\n" + base64 + "\n-----END PUBLIC KEY-----";
  }

  public static String publicKeysJson(String kid, PublicKey key) {
    return MAPPER.writeValueAsString(Map.of(kid, pemPublicKey(key)));
  }

  public static String token(
      PrivateKey privateKey, Map<String, Object> header, Map<String, Object> claims) {
    return signRaw(
        privateKey, MAPPER.writeValueAsString(header), MAPPER.writeValueAsString(claims));
  }

  public static String signRaw(PrivateKey privateKey, String headerJson, String claimsJson) {
    String signingInput =
        B64.encodeToString(headerJson.getBytes(StandardCharsets.UTF_8))
            + "."
            + B64.encodeToString(claimsJson.getBytes(StandardCharsets.UTF_8));
    try {
      Signature signature = Signature.getInstance("SHA256withRSA");
      signature.initSign(privateKey);
      signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
      return signingInput + "." + B64.encodeToString(signature.sign());
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("JWT signing failed", ex);
    }
  }
}
