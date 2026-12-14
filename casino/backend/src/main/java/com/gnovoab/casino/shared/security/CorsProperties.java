package com.gnovoab.casino.shared.security;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "casino.security.cors")
public record CorsProperties(@Nullable List<String> allowedOrigins) {

  public static final String DEFAULT_ALLOWED_ORIGIN = "http://localhost:5173";

  public List<String> effectiveAllowedOrigins() {
    if (allowedOrigins == null || allowedOrigins.isEmpty()) {
      return List.of(DEFAULT_ALLOWED_ORIGIN);
    }
    List<String> sanitized =
        allowedOrigins.stream()
            .filter(origin -> origin != null && !origin.isBlank())
            .map(String::trim)
            .toList();
    if (sanitized.isEmpty()) {
      return List.of(DEFAULT_ALLOWED_ORIGIN);
    }
    for (String origin : sanitized) {
      if ("*".equals(origin) || "null".equalsIgnoreCase(origin) || origin.contains("*")) {
        throw new IllegalStateException(
            "Wildcard or null allowed origin is forbidden by ADR-005: " + origin);
      }
    }
    return sanitized;
  }
}
