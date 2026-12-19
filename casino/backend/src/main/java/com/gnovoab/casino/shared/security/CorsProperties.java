package com.gnovoab.casino.shared.security;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "casino.security.cors")
public record CorsProperties(
    @Nullable List<String> allowedOrigins, boolean allowDevDefault, boolean allowLoopbackHttp) {

  public static final String DEFAULT_ALLOWED_ORIGIN = "http://localhost:5173";

  public List<String> effectiveAllowedOrigins() {
    List<String> sanitized =
        allowedOrigins == null
            ? List.of()
            : allowedOrigins.stream()
                .filter(origin -> origin != null && !origin.isBlank())
                .map(String::trim)
                .toList();
    if (sanitized.isEmpty()) {
      if (allowDevDefault) {
        return List.of(DEFAULT_ALLOWED_ORIGIN);
      }
      throw new IllegalStateException(
          "CASINO_ALLOWED_ORIGIN is required outside the dev profile (ADR-005)");
    }
    for (String origin : sanitized) {
      validateOrigin(origin, allowDevDefault, allowLoopbackHttp);
    }
    return sanitized;
  }

  private static void validateOrigin(
      String origin, boolean allowDevDefault, boolean allowLoopbackHttp) {
    if ("*".equals(origin) || "null".equalsIgnoreCase(origin) || origin.contains("*")) {
      throw new IllegalStateException(
          "Wildcard or null allowed origin is forbidden by ADR-005: " + origin);
    }
    URI uri;
    try {
      uri = URI.create(origin);
    } catch (IllegalArgumentException ex) {
      throw new IllegalStateException("Malformed allowed origin URI: " + origin, ex);
    }
    String scheme = uri.getScheme();
    if (scheme == null) {
      throw new IllegalStateException("Allowed origin must include a scheme: " + origin);
    }
    if (uri.getHost() == null || uri.getHost().isBlank()) {
      throw new IllegalStateException("Allowed origin must include a valid host: " + origin);
    }
    String normalizedScheme = scheme.toLowerCase(Locale.ROOT);
    boolean httpAllowed = allowDevDefault || (allowLoopbackHttp && isLoopbackHost(uri.getHost()));
    if (!"https".equals(normalizedScheme) && !(httpAllowed && "http".equals(normalizedScheme))) {
      throw new IllegalStateException(
          "Allowed origin must use https outside the dev profile or explicit loopback http in local"
              + " preview (ADR-005): "
              + origin);
    }
    if (uri.getRawUserInfo() != null) {
      throw new IllegalStateException("Allowed origin must not contain userInfo: " + origin);
    }
    if (uri.getRawPath() != null && !uri.getRawPath().isEmpty()) {
      throw new IllegalStateException(
          "Allowed origin must not contain a path or trailing slash: " + origin);
    }
    if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
      throw new IllegalStateException(
          "Allowed origin must not contain query or fragment: " + origin);
    }
  }

  private static boolean isLoopbackHost(String host) {
    String normalized = host.toLowerCase(Locale.ROOT);
    return "127.0.0.1".equals(normalized)
        || "localhost".equals(normalized)
        || "::1".equals(normalized)
        || "[::1]".equals(normalized);
  }
}
