package com.gnovoab.casino.slot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Per-verified-player POST /rounds rate-limit config (default 120 requests/minute, TENSION T-3).
 */
@ConfigurationProperties(prefix = "slot.rate-limit")
public class RateLimitProperties {

  private int postRoundsPerMinute = 120;

  public int getPostRoundsPerMinute() {
    return postRoundsPerMinute;
  }

  public void setPostRoundsPerMinute(int postRoundsPerMinute) {
    this.postRoundsPerMinute = postRoundsPerMinute;
  }

  public int validatedPerMinute() {
    if (postRoundsPerMinute <= 0) {
      throw new IllegalStateException("slot.rate-limit.post-rounds-per-minute must be positive");
    }
    return postRoundsPerMinute;
  }
}
