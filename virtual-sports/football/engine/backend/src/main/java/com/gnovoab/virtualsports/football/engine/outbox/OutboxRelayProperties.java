package com.gnovoab.virtualsports.football.engine.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Ordered outbox relay tuning (`engine.relay.*`), disabled unless explicitly enabled. */
@ConfigurationProperties("engine.relay")
public record OutboxRelayProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("100") int batchSize,
    @DefaultValue("10000") long ackTimeoutMs,
    @DefaultValue("1000") long retryInitialDelayMs,
    @DefaultValue("30000") long retryMaxDelayMs) {

  public OutboxRelayProperties {
    if (batchSize < 1 || batchSize > 1000) {
      throw new IllegalArgumentException("engine.relay.batch-size must be between 1 and 1000");
    }
    if (ackTimeoutMs < 1) {
      throw new IllegalArgumentException("engine.relay.ack-timeout-ms must be positive");
    }
    if (retryInitialDelayMs < 1
        || retryMaxDelayMs < retryInitialDelayMs
        || retryMaxDelayMs > 300_000) {
      throw new IllegalArgumentException(
          "engine.relay retry delays must be positive, capped at 300000ms, and ordered");
    }
  }
}
