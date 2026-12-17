package com.gnovoab.virtualsports.football.engine.snapshot.security;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Engine Snapshot API access-control configuration (`engine.snapshot.*`). */
@ConfigurationProperties("engine.snapshot")
public record SnapshotProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("virtual-football-engine-snapshot") String audience,
    @DefaultValue("60") long maxTokenTtlSeconds,
    @DefaultValue("120") int rateLimitPerMinute,
    @DefaultValue("0") long clockSkewSeconds,
    Map<String, Reader> readers) {

  public SnapshotProperties(
      boolean enabled,
      String audience,
      long maxTokenTtlSeconds,
      int rateLimitPerMinute,
      Map<String, Reader> readers) {
    this(enabled, audience, maxTokenTtlSeconds, rateLimitPerMinute, 0L, readers);
  }

  public SnapshotProperties {
    if (audience == null || audience.isBlank()) {
      throw new IllegalArgumentException("engine.snapshot.audience must not be blank");
    }
    if (maxTokenTtlSeconds < 1 || maxTokenTtlSeconds > 300) {
      throw new IllegalArgumentException(
          "engine.snapshot.max-token-ttl-seconds must be between 1 and 300");
    }
    if (rateLimitPerMinute < 1) {
      throw new IllegalArgumentException(
          "engine.snapshot.rate-limit-per-minute must be at least 1");
    }
    if (clockSkewSeconds < 0 || clockSkewSeconds > 30) {
      throw new IllegalArgumentException(
          "engine.snapshot.clock-skew-seconds must be between 0 and 30");
    }
    if (readers == null) {
      readers = Map.of();
    }
  }

  /** Per-reader configuration: enabled flag and multi-kid JSON map of PEM public keys. */
  public record Reader(@DefaultValue("true") boolean enabled, @DefaultValue("") String publicKeys) {

    public Reader {
      if (publicKeys == null) {
        publicKeys = "";
      }
    }
  }
}
