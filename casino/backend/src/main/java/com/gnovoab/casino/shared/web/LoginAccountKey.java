package com.gnovoab.casino.shared.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Derives the per-account rate-limit key from a login request body (AC-NFR-1).
 *
 * <p>The identifier is normalized exactly like {@code AuthService.login} matches accounts (trimmed,
 * case-insensitive), then SHA-256 hashed so the raw email/username (PII) is never held as a map key
 * or logged. Unparseable or non-textual bodies yield {@code null}: the per-IP limit still applies
 * and bean validation answers 400 downstream.
 */
final class LoginAccountKey {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private LoginAccountKey() {}

  static @Nullable String fromBody(byte[] body) {
    JsonNode identifier;
    try {
      identifier = MAPPER.readTree(body).path("identifier");
    } catch (IOException ex) {
      return null;
    }
    if (!identifier.isTextual()) {
      return null;
    }
    String normalized = identifier.asText().trim().toLowerCase(Locale.ROOT);
    if (normalized.isEmpty()) {
      return null;
    }
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 unavailable", ex);
    }
  }
}
