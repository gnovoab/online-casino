package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

import com.gnovoab.virtualsports.football.sportsbook.feed.FeedMetrics;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedRetryScheduler;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;

/**
 * Feed consumer error handler for transient infrastructure failures: never recovers/skips or
 * acknowledges the failed record, pauses its partition, resumes after bounded jittered exponential
 * backoff, and records bounded-tag metrics. Sequence gaps are handled separately by {@link
 * FeedGapCoordinator} and are never classified as poison.
 */
public class FeedErrorHandler implements CommonErrorHandler {

  private static final Logger LOG = LoggerFactory.getLogger(FeedErrorHandler.class);
  static final long BASE_BACKOFF_MS = 1000L;
  static final long MAX_BACKOFF_MS = 30_000L;

  private final FeedPartitionController partitions;
  private final FeedMetrics metrics;
  private final FeedRetryScheduler retryScheduler;
  private final Map<String, AttemptState> attempts = new ConcurrentHashMap<>();

  public FeedErrorHandler(
      FeedPartitionController partitions, FeedMetrics metrics, FeedRetryScheduler retryScheduler) {
    this.partitions = partitions;
    this.metrics = metrics;
    this.retryScheduler = retryScheduler;
  }

  @Override
  public boolean seeksAfterHandling() {
    return true;
  }

  @Override
  public boolean isAckAfterHandle() {
    return false;
  }

  @Override
  public boolean handleOne(
      Exception thrownException,
      ConsumerRecord<?, ?> record,
      Consumer<?, ?> consumer,
      MessageListenerContainer container) {
    String topic = record.topic();
    int partition = record.partition();
    long offset = record.offset();
    String key = topic + ":" + partition;
    AttemptState state =
        attempts.compute(
            key,
            (ignored, current) ->
                current != null && current.offset() == offset
                    ? new AttemptState(offset, current.attempts() + 1)
                    : new AttemptState(offset, 1));
    long delayMillis = backoffMillis(state.attempts());
    Throwable root = rootCause(thrownException);
    boolean transientDb = isTransientDb(root);
    String reason = transientDb ? FeedMetrics.PAUSE_TRANSIENT_DB : FeedMetrics.PAUSE_UNCLASSIFIED;
    if (transientDb) {
      metrics.recordTransientDbFailure(root.getClass().getSimpleName());
    }
    partitions.pause(topic, partition);
    metrics.recordPartitionPause(reason);
    LOG.warn(
        "feed_consumer_pause topic={} partition={} offset={} attempts={} delayMs={} error={}",
        topic,
        partition,
        offset,
        state.attempts(),
        delayMillis,
        root.getClass().getSimpleName());
    retryScheduler.schedule(
        Duration.ofMillis(delayMillis),
        () -> {
          partitions.resume(topic, partition);
          metrics.recordPartitionResume(reason);
        });
    // Never recovered/acknowledged: the container keeps the failed record and seeks back to it.
    return false;
  }

  static long backoffMillis(long attempts) {
    long exponential = BASE_BACKOFF_MS;
    for (long i = 1; i < attempts && exponential < MAX_BACKOFF_MS; i++) {
      exponential = Math.min(MAX_BACKOFF_MS, exponential * 2);
    }
    long maxJitter = exponential / 4;
    long jitter = Math.floorMod(UUID.randomUUID().getLeastSignificantBits(), maxJitter + 1);
    return exponential - jitter;
  }

  static Throwable rootCause(Throwable throwable) {
    Throwable current = throwable;
    for (int i = 0; i < 32; i++) {
      Throwable cause = current.getCause();
      if (cause == null || cause == current) {
        return current;
      }
      current = cause;
    }
    return current;
  }

  static boolean isTransientDb(Throwable throwable) {
    Throwable current = throwable;
    for (int i = 0; i < 32; i++) {
      if (current instanceof DataAccessException || current instanceof SQLException) {
        return true;
      }
      Throwable cause = current.getCause();
      if (cause == null || cause == current) {
        return false;
      }
      current = cause;
    }
    return false;
  }

  private record AttemptState(long offset, long attempts) {}
}
