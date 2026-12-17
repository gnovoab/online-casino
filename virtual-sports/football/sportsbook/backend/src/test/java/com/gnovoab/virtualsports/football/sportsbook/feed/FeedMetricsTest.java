package com.gnovoab.virtualsports.football.sportsbook.feed;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class FeedMetricsTest {

  @Test
  void recordsBoundedTagConsumerMetrics() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    FeedMetrics metrics = new FeedMetrics(registry);
    metrics.recordSequenceGap();
    metrics.recordGapRecovered();
    metrics.recordPartitionPause(FeedMetrics.PAUSE_SEQUENCE_GAP);
    metrics.recordPartitionResume(FeedMetrics.PAUSE_TRANSIENT_DB);
    metrics.recordTransientDbFailure("CannotAcquireLockException");
    assertThat(registry.get("vs.feed.sequence.gap").counter().count()).isEqualTo(1.0);
    assertThat(registry.get("vs.feed.sequence.gap.recovered").counter().count()).isEqualTo(1.0);
    assertThat(
            registry.get("vs.feed.consumer.pause").tag("reason", "sequence_gap").counter().count())
        .isEqualTo(1.0);
    assertThat(
            registry.get("vs.feed.consumer.resume").tag("reason", "transient_db").counter().count())
        .isEqualTo(1.0);
    assertThat(
            registry
                .get("vs.feed.transient.db.failures")
                .tag("class", "CannotAcquireLockException")
                .counter()
                .count())
        .isEqualTo(1.0);
  }

  @Test
  void retrySchedulerRunsScheduledResumeTask() throws Exception {
    ThreadFeedRetryScheduler scheduler = new ThreadFeedRetryScheduler();
    CountDownLatch ran = new CountDownLatch(1);
    scheduler.schedule(Duration.ofMillis(1), ran::countDown);
    assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue();
    scheduler.schedule(Duration.ofMillis(-5), () -> {});
    scheduler.destroy();
  }
}
