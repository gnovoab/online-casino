package com.gnovoab.casino.shared.security;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Base64;

public record RsaJwk(
    @JsonProperty("kty") String kty,
    @JsonProperty("use") String use,
    @JsonProperty("alg") String alg,
    @JsonProperty("kid") String kid,
    @JsonProperty("n") String n,
    @JsonProperty("e") String e) {

  public static RsaJwk fromPublicKey(java.security.interfaces.RSAPublicKey publicKey, String kid) {
    // RFC 7518 §6.3.1: strip leading 0x00 sign byte from modulus and exponent
    byte[] modulusBytes = publicKey.getModulus().toByteArray();
    if (modulusBytes.length > 0 && modulusBytes[0] == 0) {
      byte[] stripped = new byte[modulusBytes.length - 1];
      System.arraycopy(modulusBytes, 1, stripped, 0, stripped.length);
      modulusBytes = stripped;
    }
    byte[] exponentBytes = publicKey.getPublicExponent().toByteArray();
    if (exponentBytes.length > 0 && exponentBytes[0] == 0) {
      byte[] stripped = new byte[exponentBytes.length - 1];
      System.arraycopy(exponentBytes, 1, stripped, 0, stripped.length);
      exponentBytes = stripped;
    }

    String n = Base64.getUrlEncoder().withoutPadding().encodeToString(modulusBytes);
    String e = Base64.getUrlEncoder().withoutPadding().encodeToString(exponentBytes);

    return new RsaJwk("RSA", "sig", "RS256", kid, n, e);
  }
}
