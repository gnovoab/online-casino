package com.gnovoab.virtualsports.football.engine.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Ordered outbox relay tuning (`engine.relay.*`), disabled unless explicitly enabled. */
@ConfigurationProperties("engine.relay")
public record OutboxRelayProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("100") int batchSize,
    @DefaultValue("10000") long ackTimeoutMs) {

  public OutboxRelayProperties {
    if (batchSize < 1 || batchSize > 1000) {
      throw new IllegalArgumentException("engine.relay.batch-size must be between 1 and 1000");
    }
    if (ackTimeoutMs < 1) {
      throw new IllegalArgumentException("engine.relay.ack-timeout-ms must be positive");
    }
  }
}
