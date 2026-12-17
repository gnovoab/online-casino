package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.gnovoab.virtualsports.football.sportsbook.feed.FeedMetrics;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedRetryScheduler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.record.TimestampType;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.kafka.listener.MessageListenerContainer;

@SuppressWarnings("NullAway")
class FeedErrorHandlerTest {

  private final List<String> paused = new ArrayList<>();
  private final List<String> resumed = new ArrayList<>();
  private final FeedPartitionController partitions =
      new FeedPartitionController() {
        @Override
        public void pause(String topic, int partition) {
          paused.add(topic + ":" + partition);
        }

        @Override
        public void resume(String topic, int partition) {
          resumed.add(topic + ":" + partition);
        }
      };
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final FeedMetrics metrics = new FeedMetrics(registry);
  private final List<Duration> scheduledDelays = new ArrayList<>();
  private final List<Runnable> scheduledTasks = new ArrayList<>();
  private final FeedRetryScheduler scheduler =
      (delay, task) -> {
        scheduledDelays.add(delay);
        scheduledTasks.add(task);
      };
  private final FeedErrorHandler handler = new FeedErrorHandler(partitions, metrics, scheduler);
  private final MessageListenerContainer container = mock(MessageListenerContainer.class);

  private ConsumerRecord<String, String> record(long offset) {
    return new ConsumerRecord<>(
        "vs.soccer.match-events.v1",
        2,
        offset,
        -1L,
        TimestampType.NO_TIMESTAMP_TYPE,
        -1,
        -1,
        "vf-1",
        "{}",
        new org.apache.kafka.common.header.internals.RecordHeaders(),
        Optional.empty());
  }

  @Test
  void transientDbFailurePausesPartitionWithBoundedBackoffAndNeverSkips() {
    assertThat(handler.seeksAfterHandling()).isTrue();
    assertThat(handler.isAckAfterHandle()).isFalse();
    boolean handled =
        handler.handleOne(
            new CannotAcquireLockException("lock timeout"),
            record(42L),
            mock(org.apache.kafka.clients.consumer.Consumer.class),
            container);
    assertThat(handled).isFalse();
    assertThat(paused).containsExactly("vs.soccer.match-events.v1:2");
    assertThat(scheduledDelays).hasSize(1);
    assertThat(scheduledDelays.get(0)).isBetween(Duration.ofMillis(750), Duration.ofMillis(1000));
    assertThat(
            registry
                .get("vs.feed.transient.db.failures")
                .tag("class", "CannotAcquireLockException")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(
            registry
                .get("vs.feed.consumer.pause")
                .tag("reason", FeedMetrics.PAUSE_TRANSIENT_DB)
                .counter()
                .count())
        .isEqualTo(1.0);
    scheduledTasks.get(0).run();
    assertThat(resumed).containsExactly("vs.soccer.match-events.v1:2");
    assertThat(
            registry
                .get("vs.feed.consumer.resume")
                .tag("reason", FeedMetrics.PAUSE_TRANSIENT_DB)
                .counter()
                .count())
        .isEqualTo(1.0);
  }

  @Test
  void repeatedFailuresForSameOffsetGrowBackoffAndNewOffsetResetsIt() {
    handler.handleOne(
        new RuntimeException("boom"),
        record(42L),
        mock(org.apache.kafka.clients.consumer.Consumer.class),
        container);
    handler.handleOne(
        new RuntimeException("boom"),
        record(42L),
        mock(org.apache.kafka.clients.consumer.Consumer.class),
        container);
    assertThat(scheduledDelays.get(0)).isBetween(Duration.ofMillis(750), Duration.ofMillis(1000));
    assertThat(scheduledDelays.get(1)).isBetween(Duration.ofMillis(1500), Duration.ofMillis(2000));
    assertThat(
            registry
                .get("vs.feed.consumer.pause")
                .tag("reason", FeedMetrics.PAUSE_UNCLASSIFIED)
                .counter()
                .count())
        .isEqualTo(2.0);
    assertThat(registry.find("vs.feed.transient.db.failures").counters()).isEmpty();
    handler.handleOne(
        new RuntimeException("boom"),
        record(43L),
        mock(org.apache.kafka.clients.consumer.Consumer.class),
        container);
    assertThat(scheduledDelays.get(2)).isBetween(Duration.ofMillis(750), Duration.ofMillis(1000));
  }

  @Test
  void recognizesWrappedSqlAndNonDbErrorsAndBackoffBounds() {
    assertThat(FeedErrorHandler.isTransientDb(new RuntimeException(new SQLException("55P03"))))
        .isTrue();
    assertThat(FeedErrorHandler.isTransientDb(new CannotAcquireLockException("x"))).isTrue();
    assertThat(FeedErrorHandler.isTransientDb(new IllegalArgumentException("x"))).isFalse();
    assertThat(FeedErrorHandler.rootCause(new RuntimeException(new SQLException("x"))))
        .isInstanceOf(SQLException.class);
    assertThat(FeedErrorHandler.rootCause(new IllegalArgumentException("x")))
        .isInstanceOf(IllegalArgumentException.class);
    for (int i = 0; i < 20; i++) {
      long first = FeedErrorHandler.backoffMillis(1);
      assertThat(first).isBetween(750L, 1000L);
      assertThat(FeedErrorHandler.backoffMillis(2)).isBetween(1500L, 2000L);
      assertThat(FeedErrorHandler.backoffMillis(50)).isBetween(22500L, 30000L);
    }
  }
}
