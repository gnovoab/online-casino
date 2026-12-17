package com.gnovoab.virtualsports.football.engine.snapshot.security;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Validates Snapshot reader keys/audience/TTL (fail-fast when enabled) and creates the verifier and
 * rate limiter beans consumed by {@code SecurityConfig}.
 */
@Configuration
public class SnapshotSecurityConfig {

  @Bean
  public SnapshotReaderVerifier snapshotReaderVerifier(SnapshotProperties properties, Clock clock) {
    return new SnapshotReaderVerifier(properties, clock);
  }

  @Bean
  public SnapshotRateLimiter snapshotRateLimiter(SnapshotProperties properties, Clock clock) {
    return new SnapshotRateLimiter(properties, clock);
  }
}
