package com.gnovoab.casino.slot.round;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Canonical SHA-256 request hash locked by openapi.yaml / ADR-SL-04. */
public final class CanonicalRequestHash {

  private CanonicalRequestHash() {}

  public static String compute(String gameId, long coinValueMinorUnits, long totalBetMinorUnits) {
    String canonical =
        "slot-round-v1|" + gameId + "|" + coinValueMinorUnits + "|" + totalBetMinorUnits;
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 algorithm not available", ex);
    }
  }
}
