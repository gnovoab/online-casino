package com.gnovoab.virtualsports.football.engine.simulation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Deterministic derivation of 64-bit seeds/lock keys from stable string parts. Uses SHA-256 (never
 * a random API) so the same inputs always produce the same value for reproducible replays.
 */
public final class SeedDerivation {

  private SeedDerivation() {}

  public static long deriveLong(String... parts) {
    MessageDigest digest = sha256();
    for (String part : parts) {
      digest.update(part.getBytes(StandardCharsets.UTF_8));
      digest.update((byte) 0x1f);
    }
    byte[] hash = digest.digest();
    long value = 0L;
    for (int i = 0; i < Long.BYTES; i++) {
      value = (value << 8) | (hash[i] & 0xffL);
    }
    return value;
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is required by the Java platform", ex);
    }
  }
}
