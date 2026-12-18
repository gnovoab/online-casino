package com.gnovoab.virtualsports.football.sportsbook.feed;

import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.ApplyOutcome;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.FeedApplyService;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.ProcessedFeedMessagesRepository;
import com.gnovoab.virtualsports.football.sportsbook.feed.validation.FeedEventParser;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineService;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import java.time.Clock;
import java.time.Instant;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * Non-transactional feed ingestion orchestrator: key validation, strict parsing, messageId dedup
 * pre-check, deterministic poison quarantine (separate TX) and live apply (separate TX). Transient
 * infrastructure failures propagate so the container retries/pauses without committing offsets.
 */
@Service
public class FeedIngestionService {

  private static final Pattern KEY_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$");

  private final FeedEventParser parser;
  private final FeedApplyService applyService;
  private final ProcessedFeedMessagesRepository processed;
  private final QuarantineService quarantineService;
  private final OpsAlert opsAlert;
  private final Clock clock;

  public FeedIngestionService(
      FeedEventParser parser,
      FeedApplyService applyService,
      ProcessedFeedMessagesRepository processed,
      QuarantineService quarantineService,
      OpsAlert opsAlert,
      Clock clock) {
    this.parser = parser;
    this.applyService = applyService;
    this.processed = processed;
    this.quarantineService = quarantineService;
    this.opsAlert = opsAlert;
    this.clock = clock;
  }

  public void ingest(FeedRecordContext context) {
    Instant now = clock.instant();
    String key = context.key();
    if (key == null || !KEY_PATTERN.matcher(key).matches()) {
      quarantineService.quarantineTrigger(
          context.topic(),
          context.partition(),
          context.offset(),
          QuarantineService.UNATTRIBUTED_SERIES,
          null,
          null,
          null,
          context.payload(),
          context.headersJson(),
          DlqErrorCode.UNATTRIBUTED_KEY,
          now);
      opsAlert.error("UNATTRIBUTED_FEED_KEY", "partition-" + context.partition());
      return;
    }
    FeedEvent event;
    try {
      event = parser.parse(key, context.payload());
    } catch (FeedPoisonException poison) {
      quarantineService.quarantineTrigger(
          context.topic(),
          context.partition(),
          context.offset(),
          key,
          poison.messageId(),
          poison.sequenceNumber(),
          poison.schemaVersion(),
          context.payload(),
          context.headersJson(),
          poison.errorCode(),
          now);
      return;
    }
    if (processed.exists(event.messageId())) {
      return;
    }
    try {
      applyService.applyLive(event, context);
    } catch (FeedPoisonException poison) {
      quarantineService.quarantineTrigger(
          context.topic(),
          context.partition(),
          context.offset(),
          key,
          poison.messageId() != null ? poison.messageId() : event.messageId(),
          poison.sequenceNumber() != null ? poison.sequenceNumber() : event.sequenceNumber(),
          poison.schemaVersion() != null ? poison.schemaVersion() : event.schemaVersion(),
          context.payload(),
          context.headersJson(),
          poison.errorCode(),
          now);
    }
  }

  /** Test helper: returns the apply outcome for a valid event without quarantine handling. */
  @Nullable ApplyOutcome applyOutcome(FeedEvent event, FeedRecordContext context) {
    return applyService.applyLive(event, context);
  }
}
