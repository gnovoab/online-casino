package com.gnovoab.virtualsports.football.sportsbook.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Kafka feed consumer, DLQ relay, replay worker and snapshot recovery client config. */
@ConfigurationProperties("football.feed")
public record FeedProperties(
    @DefaultValue("vs.soccer.match-events.v1") String topic,
    @DefaultValue("vs.soccer.sportsbook.dlq.v1") String dlqTopic,
    @DefaultValue("true") boolean consumerAutoStartup,
    @DefaultValue("50") int dlqRelayBatchSize,
    @DefaultValue("1000") long dlqRelayPollIntervalMs,
    @DefaultValue("2000") long replayPollIntervalMs,
    @DefaultValue("10") int replayBatchSize,
    @DefaultValue("60s") Duration replayLeaseTtl,
    @DefaultValue("http://localhost:8081") URI snapshotBaseUrl,
    @DefaultValue("false") boolean snapshotEnabled,
    @DefaultValue("") String snapshotBearerToken) {

  public FeedProperties {
    if (topic == null || topic.isBlank() || dlqTopic == null || dlqTopic.isBlank()) {
      throw new IllegalArgumentException("football.feed topic names must not be blank");
    }
    if (dlqRelayBatchSize < 1 || replayBatchSize < 1) {
      throw new IllegalArgumentException("football.feed batch sizes must be positive");
    }
    if (dlqRelayPollIntervalMs < 1 || replayPollIntervalMs < 1) {
      throw new IllegalArgumentException("football.feed poll intervals must be positive");
    }
    if (replayLeaseTtl == null || replayLeaseTtl.isZero() || replayLeaseTtl.isNegative()) {
      throw new IllegalArgumentException("football.feed.replay-lease-ttl must be positive");
    }
    if (snapshotBaseUrl == null || !snapshotBaseUrl.isAbsolute()) {
      throw new IllegalArgumentException("football.feed.snapshot-base-url must be absolute");
    }
  }

  /** Safe null-tolerant accessor for the optional reader token. */
  public String snapshotBearerToken() {
    return snapshotBearerToken == null ? "" : snapshotBearerToken;
  }
}
