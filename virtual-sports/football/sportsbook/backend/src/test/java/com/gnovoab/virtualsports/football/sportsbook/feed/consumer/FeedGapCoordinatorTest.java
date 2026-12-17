package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.sportsbook.feed.FeedMetrics;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedRecordContext;
import com.gnovoab.virtualsports.football.sportsbook.feed.SequenceGapException;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class FeedGapCoordinatorTest {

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
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
  private final FeedGapCoordinator coordinator = new FeedGapCoordinator(partitions, metrics, clock);

  private FeedRecordContext context(long offset) {
    return new FeedRecordContext(
        "vs.soccer.match-events.v1",
        2,
        offset,
        "vf-1",
        "{}".getBytes(StandardCharsets.UTF_8),
        "{}",
        null,
        null,
        null);
  }

  @Test
  void recordsGapPausesPartitionAndTracksBackoffState() {
    SequenceGapException gap = new SequenceGapException("vf-1", 3, 4);
    coordinator.recordGap(context(42), gap);
    assertThat(paused).containsExactly("vs.soccer.match-events.v1:2");
    assertThat(coordinator.pendingCount()).isEqualTo(1);
    FeedGapCoordinator.PendingGap pending = coordinator.find("vf-1").orElseThrow();
    assertThat(pending.expectedSequence()).isEqualTo(3);
    assertThat(pending.actualSequence()).isEqualTo(4);
    assertThat(pending.attempts()).isZero();
    assertThat(coordinator.dueGaps(clock.instant())).containsExactly(pending);
    assertThat(registry.get("vs.feed.sequence.gap").counter().count()).isEqualTo(1.0);
    assertThat(
            registry
                .get("vs.feed.consumer.pause")
                .tag("reason", FeedMetrics.PAUSE_SEQUENCE_GAP)
                .counter()
                .count())
        .isEqualTo(1.0);
    // Same partition+actual sequence keeps existing backoff state instead of resetting.
    coordinator.reschedule("vf-1", 4, 3, clock.instant().plusSeconds(30));
    coordinator.recordGap(context(42), gap);
    assertThat(coordinator.find("vf-1").orElseThrow().attempts()).isEqualTo(3);
    assertThat(coordinator.dueGaps(clock.instant())).isEmpty();
    clock.advance(Duration.ofSeconds(31));
    assertThat(coordinator.dueGaps(clock.instant())).hasSize(1);
    assertThat(coordinator.hasPendingForPartition("vs.soccer.match-events.v1", 2)).isTrue();
    assertThat(coordinator.hasPendingForPartition("vs.soccer.match-events.v1", 3)).isFalse();
    assertThat(coordinator.reschedule("vf-1", 99, 4, clock.instant())).isFalse();
    assertThat(coordinator.complete("vf-1", 99)).isFalse();
    assertThat(coordinator.complete("vf-1", 4)).isTrue();
    assertThat(coordinator.pendingCount()).isZero();
  }

  @Test
  void differentGapSequenceReplacesCandidateWithFreshState() {
    coordinator.recordGap(context(40), new SequenceGapException("vf-1", 3, 4));
    coordinator.reschedule("vf-1", 4, 2, clock.instant().plusSeconds(5));
    coordinator.recordGap(context(45), new SequenceGapException("vf-1", 3, 6));
    FeedGapCoordinator.PendingGap pending = coordinator.find("vf-1").orElseThrow();
    assertThat(pending.actualSequence()).isEqualTo(6);
    assertThat(pending.attempts()).isZero();
    assertThat(pending.offset()).isEqualTo(45);
  }
}
