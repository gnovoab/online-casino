package com.gnovoab.casino.shared.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "casino.rate-limit")
public record RateLimitProperties(
    boolean enabled,
    int loginPerMinute,
    int registerPerMinute,
    int refreshPerMinute,
    int logoutPerMinute,
    int windowSeconds,
    int loginPerAccountPerMinute,
    int walletMutationPerPlayerPerMinute,
    int selfExclusionPerPlayerPerMinute) {

  public RateLimitProperties {
    if (loginPerMinute <= 0) {
      loginPerMinute = 5;
    }
    if (registerPerMinute <= 0) {
      registerPerMinute = 5;
    }
    if (refreshPerMinute <= 0) {
      refreshPerMinute = 20;
    }
    if (logoutPerMinute <= 0) {
      logoutPerMinute = 20;
    }
    if (windowSeconds <= 0) {
      windowSeconds = 60;
    }
    if (loginPerAccountPerMinute <= 0) {
      loginPerAccountPerMinute = 5;
    }
    if (walletMutationPerPlayerPerMinute <= 0) {
      walletMutationPerPlayerPerMinute = 30;
    }
    if (selfExclusionPerPlayerPerMinute <= 0) {
      selfExclusionPerPlayerPerMinute = 5;
    }
  }
}
