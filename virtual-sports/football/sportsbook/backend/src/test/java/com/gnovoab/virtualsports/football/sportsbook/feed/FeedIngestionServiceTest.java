package com.gnovoab.virtualsports.football.sportsbook.feed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.ApplyOutcome;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.FeedApplyService;
import com.gnovoab.virtualsports.football.sportsbook.feed.consumer.ProcessedFeedMessagesRepository;
import com.gnovoab.virtualsports.football.sportsbook.feed.validation.FeedEventParser;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineService;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class FeedIngestionServiceTest {

  private final FeedEventParser parser = mock(FeedEventParser.class);
  private final FeedApplyService applyService = mock(FeedApplyService.class);
  private final ProcessedFeedMessagesRepository processed =
      mock(ProcessedFeedMessagesRepository.class);
  private final QuarantineService quarantine = mock(QuarantineService.class);
  private final OpsAlert opsAlert = mock(OpsAlert.class);
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
  private final FeedIngestionService service =
      new FeedIngestionService(parser, applyService, processed, quarantine, opsAlert, clock);

  private FeedRecordContext context(String key) {
    return new FeedRecordContext(
        "vs.soccer.match-events.v1",
        2,
        42L,
        key,
        "{\"raw\":true}".getBytes(StandardCharsets.UTF_8),
        "{\"traceparent\":\"x\"}",
        null,
        null,
        null);
  }

  private FixtureEvent fixture(UUID messageId) {
    return new FixtureEvent(
        1,
        messageId,
        "vf-1",
        1,
        clock.instant(),
        "league",
        "League",
        "Home",
        "Away",
        Instant.parse("2026-12-17T13:30:00Z"));
  }

  @Test
  void unattributedMalformedKeyQuarantinesWithSentinelAndAlert() {
    service.ingest(context(null));
    service.ingest(context("-bad key"));
    verify(quarantine, org.mockito.Mockito.times(2))
        .quarantineTrigger(
            eq("vs.soccer.match-events.v1"),
            eq(2),
            eq(42L),
            eq(QuarantineService.UNATTRIBUTED_SERIES),
            isNull(),
            isNull(),
            isNull(),
            any(),
            any(),
            eq(DlqErrorCode.UNATTRIBUTED_KEY),
            eq(clock.instant()));
    verify(opsAlert, org.mockito.Mockito.times(2)).error("UNATTRIBUTED_FEED_KEY", "partition-2");
    verify(parser, never()).parse(any(), any());
  }

  @Test
  void parsePoisonQuarantinesWithMetadata() {
    when(parser.parse(eq("vf-1"), any()))
        .thenThrow(
            new FeedPoisonException(DlqErrorCode.UNKNOWN_SELECTION, UUID.randomUUID(), 3L, 1));
    service.ingest(context("vf-1"));
    verify(quarantine)
        .quarantineTrigger(
            eq("vs.soccer.match-events.v1"),
            eq(2),
            eq(42L),
            eq("vf-1"),
            any(UUID.class),
            eq(3L),
            eq(1),
            any(),
            any(),
            eq(DlqErrorCode.UNKNOWN_SELECTION),
            eq(clock.instant()));
    verify(applyService, never()).applyLive(any(), any());
  }

  @Test
  void duplicateMessageIdSkipsApply() {
    UUID messageId = UUID.randomUUID();
    FixtureEvent event = fixture(messageId);
    when(parser.parse(eq("vf-1"), any())).thenReturn(event);
    when(processed.exists(messageId)).thenReturn(true);
    service.ingest(context("vf-1"));
    verify(applyService, never()).applyLive(any(), any());
    verify(quarantine, never())
        .quarantineTrigger(
            any(), anyInt(), anyLong(), any(), any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName("sequence gap propagates without quarantine, DLQ or a processed marker")
  void sequenceGapPropagatesWithoutQuarantineDlqOrProcessedMarker() {
    UUID messageId = UUID.randomUUID();
    FixtureEvent event = fixture(messageId);
    when(parser.parse(eq("vf-1"), any())).thenReturn(event);
    when(processed.exists(messageId)).thenReturn(false);
    FeedRecordContext ctx = context("vf-1");
    when(applyService.applyLive(event, ctx)).thenThrow(new SequenceGapException("vf-1", 2, 4));
    assertThatThrownBy(() -> service.ingest(ctx)).isInstanceOf(SequenceGapException.class);
    verify(quarantine, never())
        .quarantineTrigger(
            any(), anyInt(), anyLong(), any(), any(), any(), any(), any(), any(), any(), any());
    verify(quarantine, never())
        .bufferEvent(any(), anyInt(), anyLong(), any(), any(), any(), any(), any(), any(), any());
    verify(processed, never()).insertIfAbsent(any(), any(), any(), any(), any(), any());
    verify(opsAlert, never()).error(any(), any());
    verify(opsAlert, never()).warn(any(), any());
  }

  @Test
  void appliesValidEventAndQuarantinesSemanticPoisonFromApply() {
    UUID messageId = UUID.randomUUID();
    FixtureEvent event = fixture(messageId);
    when(parser.parse(eq("vf-1"), any())).thenReturn(event);
    when(processed.exists(messageId)).thenReturn(false);
    FeedRecordContext ctx = context("vf-1");
    when(applyService.applyLive(event, ctx)).thenReturn(ApplyOutcome.APPLIED);
    service.ingest(ctx);
    verify(applyService).applyLive(event, ctx);
    assertThat(service.applyOutcome(event, ctx)).isEqualTo(ApplyOutcome.APPLIED);

    when(applyService.applyLive(event, ctx))
        .thenThrow(
            new FeedPoisonException(DlqErrorCode.SEMANTIC_VALIDATION_ERROR, null, null, null));
    service.ingest(ctx);
    verify(quarantine)
        .quarantineTrigger(
            eq("vs.soccer.match-events.v1"),
            eq(2),
            eq(42L),
            eq("vf-1"),
            eq(messageId),
            eq(1L),
            eq(1),
            any(),
            any(),
            eq(DlqErrorCode.SEMANTIC_VALIDATION_ERROR),
            eq(clock.instant()));
  }
}
