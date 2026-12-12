package com.gnovoab.casino.shared.security;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;

/**
 * Computes deterministic HMAC-SHA256 identity hashes with a server-side pepper for self-exclusion
 * anti-circumvention matching without storing raw PII in hash lookups.
 */
@Service
public class IdentityHashService {

  private static final String HMAC_ALGORITHM = "HmacSHA256";
  private static final String DEV_DEFAULT_PEPPER = "casino-dev-identity-hash-pepper-not-for-prod";

  private final byte[] pepperBytes;

  public IdentityHashService(IdentityHashProperties properties) {
    String configured = properties.pepper();
    if (configured != null && !configured.isBlank()) {
      this.pepperBytes = configured.getBytes(StandardCharsets.UTF_8);
    } else if (properties.allowDevDefault()) {
      this.pepperBytes = DEV_DEFAULT_PEPPER.getBytes(StandardCharsets.UTF_8);
    } else {
      throw new IllegalStateException("IDENTITY_HASH_PEPPER is required outside the dev profile");
    }
  }

  public String computeHash(
      String firstName, String lastName, LocalDate dateOfBirth, String postcode) {
    String canonical =
        normalizeName(firstName)
            + "|"
            + normalizeName(lastName)
            + "|"
            + dateOfBirth
            + "|"
            + normalizePostcode(postcode);
    try {
      Mac mac = Mac.getInstance(HMAC_ALGORITHM);
      mac.init(new SecretKeySpec(pepperBytes, HMAC_ALGORITHM));
      byte[] digest = mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("Failed to compute HMAC-SHA256 identity hash", ex);
    }
  }

  private static String normalizeName(String value) {
    return value.trim().toLowerCase(Locale.ROOT);
  }

  private static String normalizePostcode(String value) {
    return value.trim().replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
  }
}
