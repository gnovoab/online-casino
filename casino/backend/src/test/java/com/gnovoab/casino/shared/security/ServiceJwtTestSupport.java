package com.gnovoab.casino.shared.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Test helper for generating RSA keypairs, PEMs, and custom-signed service JWTs. */
final class ServiceJwtTestSupport {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();

  private ServiceJwtTestSupport() {}

  static KeyPair generateKeyPair() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return generator.generateKeyPair();
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  static KeyPair generateKeyPair(int bits) {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(bits);
      return generator.generateKeyPair();
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  static KeyPair generateWeakExponentKeyPair() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(
          new java.security.spec.RSAKeyGenParameterSpec(2048, java.math.BigInteger.valueOf(3)));
      return generator.generateKeyPair();
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  static String publicPem(KeyPair pair) {
    return pem("PUBLIC KEY", pair.getPublic().getEncoded());
  }

  static String privatePem(KeyPair pair) {
    return pem("PRIVATE KEY", pair.getPrivate().getEncoded());
  }

  private static String pem(String type, byte[] der) {
    return "-----BEGIN "
        + type
        + "-----\n"
        + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der)
        + "\n-----END "
        + type
        + "-----";
  }

  static String base64Url(String raw) {
    return URL_ENCODER.encodeToString(raw.getBytes(StandardCharsets.UTF_8));
  }

  static String decodeBase64Url(String encoded) {
    return new String(URL_DECODER.decode(encoded), StandardCharsets.UTF_8);
  }

  static String signRaw(String headerJson, String claimsJson, PrivateKey privateKey) {
    try {
      String header = base64Url(headerJson);
      String payload = base64Url(claimsJson);
      String signingInput = header + "." + payload;
      Signature signer = Signature.getInstance("SHA256withRSA");
      signer.initSign(privateKey);
      signer.update(signingInput.getBytes(StandardCharsets.UTF_8));
      return signingInput + "." + URL_ENCODER.encodeToString(signer.sign());
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  static String signJson(
      Map<String, Object> header, Map<String, Object> claims, PrivateKey privateKey) {
    return signRaw(toJson(header), toJson(claims), privateKey);
  }

  static String toJson(Object value) {
    try {
      return MAPPER.writeValueAsString(value);
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  static Map<String, Object> header(String kid) {
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("alg", "RS256");
    header.put("typ", "JWT");
    header.put("kid", kid);
    return header;
  }

  static Map<String, Object> validClaims(String iss, long nowEpoch) {
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", iss);
    claims.put("sub", iss);
    claims.put("aud", "casino-wallet-internal");
    claims.put("iat", nowEpoch - 10L);
    claims.put("exp", nowEpoch + 50L);
    claims.put("jti", UUID.randomUUID().toString());
    return claims;
  }

  static String signServiceToken(
      KeyPair keyPair,
      String kid,
      String iss,
      long nowEpoch,
      @Nullable Map<String, Object> headerMutator) {
    Map<String, Object> header = header(kid);
    if (headerMutator != null) {
      header.putAll(headerMutator);
    }
    return signJson(header, validClaims(iss, nowEpoch), keyPair.getPrivate());
  }
}
