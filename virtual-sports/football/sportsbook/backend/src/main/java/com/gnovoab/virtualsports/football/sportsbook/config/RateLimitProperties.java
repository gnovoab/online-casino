package com.gnovoab.virtualsports.football.sportsbook.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Per-player inbound rate limits for the Player API. */
@ConfigurationProperties("football.rate-limits")
public record RateLimitProperties(
    @DefaultValue("30") int placementPerMinute, @DefaultValue("120") int readsPerMinute) {

  public RateLimitProperties {
    if (placementPerMinute < 1 || placementPerMinute > 60_000) {
      throw new IllegalArgumentException(
          "football.rate-limits.placement-per-minute is out of range");
    }
    if (readsPerMinute < 1 || readsPerMinute > 60_000) {
      throw new IllegalArgumentException("football.rate-limits.reads-per-minute is out of range");
    }
  }
}
