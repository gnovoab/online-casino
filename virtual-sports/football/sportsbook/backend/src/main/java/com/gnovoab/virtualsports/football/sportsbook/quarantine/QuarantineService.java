package com.gnovoab.virtualsports.football.sportsbook.quarantine;

import com.gnovoab.virtualsports.football.sportsbook.feed.DlqErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Per-seriesId deterministic poison quarantine and ordered buffering (zero HTTP). */
@Service
public class QuarantineService {

  public static final String UNATTRIBUTED_SERIES = "__UNATTRIBUTED__";

  private final MatchReadModelService readModel;
  private final QuarantineBufferRepository buffer;
  private final QuarantineMetrics metrics;

  public QuarantineService(
      MatchReadModelService readModel,
      QuarantineBufferRepository buffer,
      QuarantineMetrics metrics) {
    this.readModel = readModel;
    this.buffer = buffer;
    this.metrics = metrics;
  }

  /**
   * Deterministic poison path in its own transaction: mark/placeholder the match quarantined,
   * insert the idempotent trigger buffer row, never insert processed_feed_messages.
   */
  @Transactional
  public void quarantineTrigger(
      String topic,
      int partition,
      long kafkaOffset,
      String seriesId,
      @Nullable UUID messageId,
      @Nullable Long sequenceNumber,
      @Nullable Integer schemaVersion,
      byte[] payload,
      String headersJson,
      DlqErrorCode errorCode,
      Instant now) {
    if (!UNATTRIBUTED_SERIES.equals(seriesId)) {
      Optional<MatchRow> existing = readModel.lockMatchForUpdate(seriesId);
      if (existing.isPresent()) {
        readModel.quarantineMatch(seriesId, errorCode.name(), now);
      } else {
        readModel.insertQuarantinedPlaceholder(seriesId, "UNKNOWN_SERIES", now);
      }
    }
    buffer.insertIfAbsent(
        topic,
        partition,
        kafkaOffset,
        seriesId,
        messageId,
        sequenceNumber,
        schemaVersion,
        payload,
        headersJson,
        errorCode.name(),
        true,
        now);
    metrics.recordQuarantine(errorCode.name());
  }

  /** Marks a buffered row applied/fenced with its replay outcome (quarantine module ownership). */
  public boolean markRowReplayedApplied(long rowId, String outcome, Instant now) {
    return buffer.markApplied(rowId, now, outcome);
  }

  /** Records a deterministic replay failure on a buffered row (applied_at stays NULL). */
  public boolean markRowReplayFailed(long rowId, Instant now) {
    return buffer.markReplayFailed(rowId, now);
  }

  /** Clears DLQ publication markers for the series triggers so a new alert is emitted. */
  public void clearDlqPublishedForSeriesTriggers(String seriesId) {
    buffer.clearDlqPublishedForSeriesTriggers(seriesId);
  }

  /** Buffers a subsequent event for a quarantined/replaying series inside the caller's TX. */
  public void bufferEvent(
      String topic,
      int partition,
      long kafkaOffset,
      String seriesId,
      @Nullable UUID messageId,
      @Nullable Long sequenceNumber,
      @Nullable Integer schemaVersion,
      byte[] payload,
      String headersJson,
      Instant now) {
    buffer.insertIfAbsent(
        topic,
        partition,
        kafkaOffset,
        seriesId,
        messageId,
        sequenceNumber,
        schemaVersion,
        payload,
        headersJson,
        null,
        false,
        now);
  }
}
