package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

import com.gnovoab.virtualsports.football.sportsbook.feed.FeedMetrics;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedRecordContext;
import com.gnovoab.virtualsports.football.sportsbook.feed.SequenceGapException;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Records per-series sequence gaps seen by the consumer, pauses the Kafka partition without
 * committing the gap offset, and tracks bounded-backoff snapshot recovery state for the worker.
 */
@Component
public class FeedGapCoordinator {

  private static final Logger LOG = LoggerFactory.getLogger(FeedGapCoordinator.class);

  public record PendingGap(
      String topic,
      int partition,
      long offset,
      String seriesId,
      long expectedSequence,
      long actualSequence,
      @Nullable String traceParent,
      @Nullable String traceState,
      @Nullable String correlationId,
      Instant recordedAt,
      int attempts,
      Instant nextAttemptAt) {}

  private final Map<String, PendingGap> gaps = new ConcurrentHashMap<>();
  private final FeedPartitionController partitions;
  private final FeedMetrics metrics;
  private final Clock clock;

  public FeedGapCoordinator(FeedPartitionController partitions, FeedMetrics metrics, Clock clock) {
    this.partitions = partitions;
    this.metrics = metrics;
    this.clock = clock;
  }

  public void recordGap(FeedRecordContext context, SequenceGapException gap) {
    Instant now = clock.instant();
    PendingGap candidate =
        new PendingGap(
            context.topic(),
            context.partition(),
            context.offset(),
            gap.seriesId(),
            gap.expectedSequence(),
            gap.actualSequence(),
            context.traceParent(),
            context.traceState(),
            context.correlationId(),
            now,
            0,
            now);
    gaps.compute(
        gap.seriesId(),
        (key, existing) ->
            existing != null
                    && existing.partition() == context.partition()
                    && existing.actualSequence() == gap.actualSequence()
                ? existing
                : candidate);
    partitions.pause(context.topic(), context.partition());
    metrics.recordSequenceGap();
    metrics.recordPartitionPause(FeedMetrics.PAUSE_SEQUENCE_GAP);
    LOG.warn(
        "feed_sequence_gap seriesId={} expected={} actual={} partition={} offset={}",
        gap.seriesId(),
        gap.expectedSequence(),
        gap.actualSequence(),
        context.partition(),
        context.offset());
  }

  public List<PendingGap> dueGaps(Instant now) {
    return gaps.values().stream()
        .filter(gap -> !gap.nextAttemptAt().isAfter(now))
        .sorted(Comparator.comparing(PendingGap::recordedAt).thenComparing(PendingGap::seriesId))
        .toList();
  }

  public boolean complete(String seriesId, long actualSequence) {
    PendingGap removed =
        gaps.computeIfPresent(
            seriesId,
            (key, existing) -> existing.actualSequence() == actualSequence ? null : existing);
    return removed == null && !gaps.containsKey(seriesId);
  }

  public boolean reschedule(
      String seriesId, long actualSequence, int attempts, Instant nextAttemptAt) {
    boolean[] updated = {false};
    gaps.computeIfPresent(
        seriesId,
        (key, existing) -> {
          if (existing.actualSequence() != actualSequence) {
            return existing;
          }
          updated[0] = true;
          return new PendingGap(
              existing.topic(),
              existing.partition(),
              existing.offset(),
              existing.seriesId(),
              existing.expectedSequence(),
              existing.actualSequence(),
              existing.traceParent(),
              existing.traceState(),
              existing.correlationId(),
              existing.recordedAt(),
              attempts,
              nextAttemptAt);
        });
    return updated[0];
  }

  public boolean hasPendingForPartition(String topic, int partition) {
    return gaps.values().stream()
        .anyMatch(gap -> gap.topic().equals(topic) && gap.partition() == partition);
  }

  public Optional<PendingGap> find(String seriesId) {
    return Optional.ofNullable(gaps.get(seriesId));
  }

  public int pendingCount() {
    return gaps.size();
  }
}
