package com.gnovoab.virtualsports.football.engine.infrastructure.outbox;

import com.gnovoab.virtualsports.football.engine.outbox.OutboxRelay;
import com.gnovoab.virtualsports.football.engine.outbox.RelayResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Scheduled driver for the ordered outbox relay (disabled unless engine.relay.enabled=true). */
@Component
@ConditionalOnProperty(prefix = "engine.relay", name = "enabled", havingValue = "true")
public final class KafkaOutboxRelayRunner {

  private static final Logger LOG = LoggerFactory.getLogger(KafkaOutboxRelayRunner.class);

  private final OutboxRelay outboxRelay;

  public KafkaOutboxRelayRunner(OutboxRelay outboxRelay) {
    this.outboxRelay = outboxRelay;
  }

  @Scheduled(fixedDelayString = "${engine.relay.poll-interval-ms:1000}")
  public void poll() {
    try {
      RelayResult result = outboxRelay.relayPending();
      if (result.failed() > 0) {
        LOG.warn(
            "Outbox relay batch stopped on failure published={} failed={}",
            result.published(),
            result.failed());
      }
    } catch (RuntimeException ex) {
      LOG.warn("Outbox relay poll failed: {}", ex.getClass().getSimpleName());
    }
  }
}
