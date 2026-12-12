package com.gnovoab.casino.shared.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "casino.rate-limit")
public record RateLimitProperties(
    boolean enabled, int loginPerMinute, int registerPerMinute, int windowSeconds) {

  public RateLimitProperties {
    if (loginPerMinute <= 0) {
      loginPerMinute = 5;
    }
    if (registerPerMinute <= 0) {
      registerPerMinute = 5;
    }
    if (windowSeconds <= 0) {
      windowSeconds = 60;
    }
  }
}
