package com.gnovoab.casino.shared.security;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/** Parses and validates configured service RSA public keys (ADR-006 D1 startup/token checks). */
final class RsaPemParser {

  static final BigInteger MIN_EXPONENT = BigInteger.valueOf(65537);
  static final int MIN_MODULUS_BITS = 2048;

  private RsaPemParser() {}

  static RSAPublicKey parseServicePublicKey(String kid, String pem) {
    if (pem == null || pem.isBlank()) {
      throw new IllegalStateException("Configured RSA public key must be non-blank: kid=" + kid);
    }
    try {
      String stripped =
          pem.replaceAll("-----BEGIN [A-Z ]+-----", "")
              .replaceAll("-----END [A-Z ]+-----", "")
              .replaceAll("\\s+", "");
      byte[] keyBytes = Base64.getDecoder().decode(stripped);
      PublicKey publicKey =
          KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(keyBytes));
      if (!(publicKey instanceof RSAPublicKey rsaPublicKey)) {
        throw new IllegalStateException("Configured key is not an RSAPublicKey: kid=" + kid);
      }
      if (rsaPublicKey.getModulus().bitLength() < MIN_MODULUS_BITS) {
        throw new IllegalStateException(
            "Configured RSA public key modulus must be at least 2048 bits: kid=" + kid);
      }
      if (rsaPublicKey.getPublicExponent().compareTo(MIN_EXPONENT) < 0) {
        throw new IllegalStateException(
            "Configured RSA public exponent must be at least 65537: kid=" + kid);
      }
      return rsaPublicKey;
    } catch (GeneralSecurityException | IllegalArgumentException ex) {
      throw new IllegalStateException("Invalid RSA public key PEM for kid=" + kid, ex);
    }
  }
}
