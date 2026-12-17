package com.gnovoab.casino.shared.security;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigInteger;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;

/**
 * RFC 7517 RSA public JWK for RS256 JWT signature verification. Never contains private key
 * parameters ({@code d}, {@code p}, {@code q}, {@code dp}, {@code dq}, {@code qi}) because the
 * record only exposes the public fields listed here (ADR-006 D2, TM-L1).
 */
public record RsaJwk(
    @JsonProperty("kty") String kty,
    @JsonProperty("use") String use,
    @JsonProperty("alg") String alg,
    @JsonProperty("kid") String kid,
    @JsonProperty("n") String n,
    @JsonProperty("e") String e) {

  private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();

  public static RsaJwk fromPublicKey(RSAPublicKey publicKey, String kid) {
    return new RsaJwk(
        "RSA",
        "sig",
        "RS256",
        kid,
        encodeBase64UrlUnsigned(publicKey.getModulus()),
        encodeBase64UrlUnsigned(publicKey.getPublicExponent()));
  }

  /**
   * Encodes an unsigned big-endian BigInteger to Base64URL without padding, stripping any leading
   * {@code 0x00} sign byte per RFC 7518 §6.3.1.
   */
  static String encodeBase64UrlUnsigned(BigInteger value) {
    byte[] bytes = value.toByteArray();
    if (bytes.length > 1 && bytes[0] == 0) {
      byte[] stripped = new byte[bytes.length - 1];
      System.arraycopy(bytes, 1, stripped, 0, stripped.length);
      bytes = stripped;
    }
    return URL_ENCODER.encodeToString(bytes);
  }
}
