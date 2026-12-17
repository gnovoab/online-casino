package com.gnovoab.casino.slot.testsupport;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/** Test helpers for generating RSA keypairs, JWKS JSON and signed RS256 JWTs. */
public final class RsaTestSupport {

  public static final String DEFAULT_KID = "test-kid";
  public static final String DEFAULT_ISSUER = "https://casino.gnovoab.com";
  public static final String DEFAULT_AUDIENCE = "casino-api";

  private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final KeyPair SHARED_KEY_PAIR = generateKeyPair(2048);

  private RsaTestSupport() {}

  public static KeyPair sharedKeyPair() {
    return SHARED_KEY_PAIR;
  }

  public static KeyPair generateKeyPair(int bits) {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(bits);
      return generator.generateKeyPair();
    } catch (Exception ex) {
      throw new IllegalStateException("Unable to generate RSA key pair", ex);
    }
  }

  public static String jwksJson(String kid, RSAPublicKey publicKey) {
    return "{\"keys\":[{\"kty\":\"RSA\",\"use\":\"sig\",\"alg\":\"RS256\",\"kid\":\""
        + kid
        + "\",\"n\":\""
        + encodeUnsigned(publicKey.getModulus())
        + "\",\"e\":\""
        + encodeUnsigned(publicKey.getPublicExponent())
        + "\"}]}";
  }

  public static String jwksJson(KeyPair keyPair, String kid) {
    return jwksJson(kid, (RSAPublicKey) keyPair.getPublic());
  }

  public static String encodeUnsigned(BigInteger value) {
    byte[] bytes = value.toByteArray();
    if (bytes.length > 1 && bytes[0] == 0) {
      byte[] stripped = new byte[bytes.length - 1];
      System.arraycopy(bytes, 1, stripped, 0, stripped.length);
      bytes = stripped;
    }
    return URL_ENCODER.encodeToString(bytes);
  }

  public static String encodeJson(Object value) {
    return URL_ENCODER.encodeToString(
        MAPPER.writeValueAsString(value).getBytes(StandardCharsets.UTF_8));
  }

  public static String signRaw(PrivateKey privateKey, String headerJson, String payloadJson) {
    String header = URL_ENCODER.encodeToString(headerJson.getBytes(StandardCharsets.UTF_8));
    String payload = URL_ENCODER.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
    String signingInput = header + "." + payload;
    try {
      Signature signer = Signature.getInstance("SHA256withRSA");
      signer.initSign(privateKey);
      signer.update(signingInput.getBytes(StandardCharsets.US_ASCII));
      String signature = URL_ENCODER.encodeToString(signer.sign());
      return signingInput + "." + signature;
    } catch (Exception ex) {
      throw new IllegalStateException("Unable to sign test JWT", ex);
    }
  }

  public static String headerJson(
      @Nullable String alg, @Nullable String typ, @Nullable String kid) {
    Map<String, Object> header = new LinkedHashMap<>();
    if (alg != null) {
      header.put("alg", alg);
    }
    if (typ != null) {
      header.put("typ", typ);
    }
    if (kid != null) {
      header.put("kid", kid);
    }
    return MAPPER.writeValueAsString(header);
  }

  public static String defaultHeaderJson() {
    return headerJson("RS256", "JWT", DEFAULT_KID);
  }

  public static String claimsJson(
      @Nullable String issuer,
      @Nullable String audience,
      @Nullable String subject,
      @Nullable Long exp,
      @Nullable Long nbf) {
    Map<String, Object> claims = new LinkedHashMap<>();
    if (issuer != null) {
      claims.put("iss", issuer);
    }
    if (audience != null) {
      claims.put("aud", audience);
    }
    if (subject != null) {
      claims.put("sub", subject);
    }
    if (exp != null) {
      claims.put("exp", exp);
    }
    if (nbf != null) {
      claims.put("nbf", nbf);
    }
    return MAPPER.writeValueAsString(claims);
  }

  public static String token(
      PrivateKey privateKey,
      String kid,
      String issuer,
      String audience,
      String subject,
      long expEpoch,
      @Nullable Long nbfEpoch) {
    return signRaw(
        privateKey,
        headerJson("RS256", "JWT", kid),
        claimsJson(issuer, audience, subject, expEpoch, nbfEpoch));
  }
}
