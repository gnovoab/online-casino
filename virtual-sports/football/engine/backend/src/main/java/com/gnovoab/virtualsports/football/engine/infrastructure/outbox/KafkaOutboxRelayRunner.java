package com.gnovoab.virtualsports.football.engine.infrastructure.outbox;

import com.gnovoab.virtualsports.football.engine.outbox.OutboxRelay;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxRelayProperties;
import com.gnovoab.virtualsports.football.engine.outbox.RelayResult;
import java.time.Clock;
import java.time.Instant;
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
  private final OutboxRelayProperties properties;
  private final Clock clock;
  private int consecutiveFailures;
  private Instant nextAttemptAt = Instant.MIN;

  public KafkaOutboxRelayRunner(
      OutboxRelay outboxRelay, OutboxRelayProperties properties, Clock clock) {
    this.outboxRelay = outboxRelay;
    this.properties = properties;
    this.clock = clock;
  }

  @Scheduled(fixedDelayString = "${engine.relay.poll-interval-ms:1000}")
  public void poll() {
    Instant now = clock.instant();
    if (now.isBefore(nextAttemptAt)) {
      return;
    }
    try {
      RelayResult result = outboxRelay.relayPending();
      if (result.failed() > 0) {
        failure(
            now,
            "Outbox relay batch stopped on failure published="
                + result.published()
                + " failed="
                + result.failed());
      } else {
        success();
      }
    } catch (RuntimeException ex) {
      failure(now, "Outbox relay poll failed: " + ex.getClass().getSimpleName());
    }
  }

  private void failure(Instant now, String message) {
    consecutiveFailures++;
    long delayMs = retryDelayMs();
    nextAttemptAt = now.plusMillis(delayMs);
    LOG.warn("{} attempts={} nextRetryInMs={}", message, consecutiveFailures, delayMs);
  }

  private void success() {
    if (consecutiveFailures > 0) {
      LOG.info("Outbox relay recovered after failures={}", consecutiveFailures);
    }
    consecutiveFailures = 0;
    nextAttemptAt = Instant.MIN;
  }

  private long retryDelayMs() {
    long delay = properties.retryInitialDelayMs();
    long max = properties.retryMaxDelayMs();
    for (int attempt = 1; attempt < consecutiveFailures && delay < max; attempt++) {
      delay = delay > max / 2 ? max : delay * 2;
    }
    return Math.min(delay, max);
  }
}
