package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetStateMachine;
import com.gnovoab.virtualsports.football.sportsbook.feed.DlqErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedPoisonException;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedRecordContext;
import com.gnovoab.virtualsports.football.sportsbook.feed.FixtureEvent;
import com.gnovoab.virtualsports.football.sportsbook.feed.OddsEvent;
import com.gnovoab.virtualsports.football.sportsbook.feed.ResultEvent;
import com.gnovoab.virtualsports.football.sportsbook.feed.SequenceGapException;
import com.gnovoab.virtualsports.football.sportsbook.feed.validation.FeedEventParser;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineBufferRow;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MarketSelectionRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.ReplayState;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultValue;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

@SuppressWarnings("NullAway")
class FeedApplyServiceTest {

  private static final String SERIES = "vf-1";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final MatchReadModelService readModel = mock(MatchReadModelService.class);
  private final ProcessedFeedMessagesRepository processed =
      mock(ProcessedFeedMessagesRepository.class);
  private final QuarantineService quarantine = mock(QuarantineService.class);
  private final BetStateMachine betStateMachine = mock(BetStateMachine.class);
  private final OpsAlert opsAlert = mock(OpsAlert.class);
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
  private final FeedApplyService service =
      new FeedApplyService(
          readModel,
          processed,
          quarantine,
          betStateMachine,
          new FeedEventParser(),
          opsAlert,
          clock,
          JSON);

  private MatchRow match(long lastSeq, boolean quarantined, ReplayState replayState) {
    return new MatchRow(
        SERIES,
        "league",
        "League",
        "Home",
        "Away",
        Instant.parse("2026-12-17T13:30:00Z"),
        lastSeq,
        quarantined,
        quarantined ? "INVALID_JSON" : null,
        quarantined ? clock.instant() : null,
        replayState,
        null,
        replayState == ReplayState.IN_PROGRESS ? "owner" : null,
        replayState == ReplayState.IN_PROGRESS ? UUID.randomUUID() : null,
        replayState == ReplayState.IN_PROGRESS ? clock.instant().plusSeconds(60) : null,
        clock.instant(),
        clock.instant());
  }

  private FeedRecordContext context() {
    return new FeedRecordContext(
        "vs.soccer.match-events.v1",
        0,
        10L,
        SERIES,
        "{}".getBytes(StandardCharsets.UTF_8),
        "{\"traceparent\":\"00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01\",\"x-correlation-id\":\"corr-1\"}",
        "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
        null,
        "corr-1");
  }

  private FixtureEvent fixture(long seq, UUID messageId) {
    return new FixtureEvent(
        1,
        messageId,
        SERIES,
        seq,
        clock.instant(),
        "league",
        "League",
        "Home",
        "Away",
        Instant.parse("2026-12-17T13:30:00Z"));
  }

  private OddsEvent odds(long seq, UUID messageId, SelectionStatus marketStatus, String code) {
    return new OddsEvent(
        1,
        messageId,
        SERIES,
        seq,
        clock.instant(),
        clock.instant().plusSeconds(60),
        2,
        List.of(
            new OddsEvent.MarketSnapshot(
                "1X2",
                "Match Result",
                marketStatus,
                List.of(
                    new OddsEvent.SelectionSnapshot(
                        code, SelectionStatus.OPEN, new BigDecimal("2.10"))))));
  }

  private ResultEvent result(
      long seq, UUID messageId, List<ResultEvent.SelectionOutcome> outcomes) {
    return new ResultEvent(1, messageId, SERIES, seq, clock.instant(), outcomes);
  }

  private MarketSelectionRow selection(String code, UUID id) {
    return new MarketSelectionRow(
        id,
        SERIES,
        "1X2",
        "Match Result",
        code,
        SelectionStatus.OPEN,
        new BigDecimal("2.10"),
        1,
        clock.instant().plusSeconds(60),
        2,
        clock.instant(),
        clock.instant());
  }

  @Test
  void appliesNewFixtureAndHandlesDuplicateMarker() {
    UUID messageId = UUID.randomUUID();
    when(readModel.lockMatchForUpdate(SERIES)).thenReturn(Optional.empty());
    when(processed.insertIfAbsent(eq(messageId), eq(SERIES), eq(1L), eq(0), eq(10L), any()))
        .thenReturn(true, false);
    assertThat(service.applyLive(fixture(1, messageId), context())).isEqualTo(ApplyOutcome.APPLIED);
    verify(readModel).insertMatch(any(MatchRow.class));
    assertThat(service.applyLive(fixture(1, messageId), context()))
        .isEqualTo(ApplyOutcome.DUPLICATE_NOOP);
  }

  @Test
  void fixtureExistingPaths() {
    UUID messageId = UUID.randomUUID();
    MatchRow existing = match(0, false, ReplayState.NONE);
    when(readModel.lockMatchForUpdate(SERIES)).thenReturn(Optional.of(existing));
    when(processed.insertIfAbsent(eq(messageId), eq(SERIES), eq(1L), anyInt(), any(), any()))
        .thenReturn(true);
    assertThat(service.applyLive(fixture(1, messageId), context())).isEqualTo(ApplyOutcome.APPLIED);
    verify(readModel)
        .updateFixture(
            eq(SERIES), eq("league"), eq("League"), eq("Home"), eq("Away"), any(), eq(1L), any());

    when(readModel.lockMatchForUpdate(SERIES))
        .thenReturn(Optional.of(match(1, false, ReplayState.NONE)));
    assertThat(service.applyLive(fixture(1, UUID.randomUUID()), context()))
        .isEqualTo(ApplyOutcome.FENCED);
    verify(processed, org.mockito.Mockito.times(2))
        .insertIfAbsent(any(), any(), any(), anyInt(), any(), any());

    when(readModel.lockMatchForUpdate(SERIES))
        .thenReturn(Optional.of(match(0, true, ReplayState.NONE)));
    assertThat(service.applyLive(fixture(1, UUID.randomUUID()), context()))
        .isEqualTo(ApplyOutcome.BUFFERED);
    verify(quarantine)
        .bufferEvent(
            any(), anyInt(), anyLong(), eq(SERIES), any(), any(), any(), any(), any(), any());

    when(readModel.lockMatchForUpdate(SERIES))
        .thenReturn(Optional.of(match(0, false, ReplayState.IN_PROGRESS)));
    assertThat(service.applyLive(fixture(1, UUID.randomUUID()), context()))
        .isEqualTo(ApplyOutcome.BUFFERED);
  }

  @Test
  void nonFixtureMissingMatchIsPoison() {
    UUID messageId = UUID.randomUUID();
    when(readModel.lockMatchForUpdate(SERIES)).thenReturn(Optional.empty());
    assertThatThrownBy(
            () -> service.applyLive(odds(2, messageId, SelectionStatus.OPEN, "HOME"), context()))
        .isInstanceOf(FeedPoisonException.class)
        .extracting(ex -> ((FeedPoisonException) ex).errorCode())
        .isEqualTo(DlqErrorCode.SEMANTIC_VALIDATION_ERROR);
  }

  @Test
  void nonFixtureBufferedFencedGapDuplicate() {
    UUID messageId = UUID.randomUUID();
    OddsEvent event = odds(2, messageId, SelectionStatus.OPEN, "HOME");
    when(readModel.lockMatchForUpdate(SERIES))
        .thenReturn(Optional.of(match(1, true, ReplayState.NONE)));
    assertThat(service.applyLive(event, context())).isEqualTo(ApplyOutcome.BUFFERED);
    verify(quarantine)
        .bufferEvent(any(), anyInt(), anyLong(), any(), any(), any(), any(), any(), any(), any());

    when(readModel.lockMatchForUpdate(SERIES))
        .thenReturn(Optional.of(match(2, false, ReplayState.NONE)));
    assertThat(service.applyLive(event, context())).isEqualTo(ApplyOutcome.FENCED);
    verify(processed).insertIfAbsent(eq(messageId), eq(SERIES), eq(2L), anyInt(), any(), any());

    when(readModel.lockMatchForUpdate(SERIES))
        .thenReturn(Optional.of(match(0, false, ReplayState.NONE)));
    assertThatThrownBy(() -> service.applyLive(event, context()))
        .isInstanceOf(SequenceGapException.class);

    when(readModel.lockMatchForUpdate(SERIES))
        .thenReturn(Optional.of(match(1, false, ReplayState.NONE)));
    when(processed.insertIfAbsent(eq(messageId), eq(SERIES), eq(2L), anyInt(), any(), any()))
        .thenReturn(false);
    assertThat(service.applyLive(event, context())).isEqualTo(ApplyOutcome.DUPLICATE_NOOP);
  }

  @Test
  void appliesOddsUpsertsSuspendsOmittedAndMarksAnomaly() {
    UUID messageId = UUID.randomUUID();
    UUID keptId = UUID.randomUUID();
    UUID omittedId = UUID.randomUUID();
    when(readModel.lockMatchForUpdate(SERIES))
        .thenReturn(Optional.of(match(1, false, ReplayState.NONE)));
    when(processed.insertIfAbsent(eq(messageId), eq(SERIES), eq(2L), anyInt(), any(), any()))
        .thenReturn(true);
    when(readModel.lockSelectionsForUpdateOrdered(SERIES))
        .thenReturn(List.of(selection("HOME", keptId), selection("AWAY", omittedId)));
    OddsEvent event = odds(2, messageId, SelectionStatus.SUSPENDED, "HOME");
    assertThat(service.applyLive(event, context())).isEqualTo(ApplyOutcome.APPLIED);
    verify(readModel)
        .upsertSelection(
            eq(SERIES),
            eq("1X2"),
            eq("Match Result"),
            eq("HOME"),
            eq(SelectionStatus.SUSPENDED),
            eq(new BigDecimal("2.10")),
            eq(2L),
            eq(clock.instant().plusSeconds(60)),
            eq(2L),
            eq(clock.instant()));
    verify(readModel).markSelectionSuspended(omittedId, 2, clock.instant());
    verify(opsAlert).warn("ODDS_OMITTED_SELECTION", SERIES);
    verify(readModel).updateLastAppliedSequence(SERIES, 2, clock.instant());
  }

  @Test
  void appliesResultSettlesOpenBetsOnceAndKeepsIrreversible() {
    UUID messageId = UUID.randomUUID();
    UUID homeId = UUID.randomUUID();
    UUID drawId = UUID.randomUUID();
    when(readModel.lockMatchForUpdate(SERIES))
        .thenReturn(Optional.of(match(2, false, ReplayState.NONE)));
    when(processed.insertIfAbsent(eq(messageId), eq(SERIES), eq(3L), anyInt(), any(), any()))
        .thenReturn(true);
    when(readModel.lockSelectionsForUpdateOrdered(SERIES))
        .thenReturn(List.of(selection("HOME", homeId), selection("DRAW", drawId)));
    when(readModel.insertResultOnce(any())).thenReturn(true, false);
    ResultEvent event =
        result(
            3,
            messageId,
            List.of(
                new ResultEvent.SelectionOutcome("1X2", "HOME", SelectionResultValue.WON, false),
                new ResultEvent.SelectionOutcome("1X2", "DRAW", SelectionResultValue.LOST, true)));
    assertThat(service.applyLive(event, context())).isEqualTo(ApplyOutcome.APPLIED);
    ArgumentCaptor<WalletCallContext> ctx = ArgumentCaptor.forClass(WalletCallContext.class);
    verify(betStateMachine)
        .settleOpenBetsForSelection(
            eq(homeId), eq(SelectionResultValue.WON), eq(clock.instant()), ctx.capture());
    verify(betStateMachine, never()).settleOpenBetsForSelection(eq(drawId), any(), any(), any());
    assertThat(ctx.getValue().correlationId()).isEqualTo("corr-1");
    assertThat(ctx.getValue().traceParent()).startsWith("00-4bf92f");
    verify(readModel).updateLastAppliedSequence(SERIES, 3, clock.instant());
  }

  @Test
  void resultUnknownSelectionIsPoison() {
    UUID messageId = UUID.randomUUID();
    when(readModel.lockMatchForUpdate(SERIES))
        .thenReturn(Optional.of(match(2, false, ReplayState.NONE)));
    when(processed.insertIfAbsent(eq(messageId), eq(SERIES), eq(3L), anyInt(), any(), any()))
        .thenReturn(true);
    when(readModel.lockSelectionsForUpdateOrdered(SERIES)).thenReturn(List.of());
    ResultEvent event =
        result(
            3,
            messageId,
            List.of(
                new ResultEvent.SelectionOutcome("1X2", "HOME", SelectionResultValue.WON, false)));
    assertThatThrownBy(() -> service.applyLive(event, context()))
        .isInstanceOf(FeedPoisonException.class)
        .extracting(ex -> ((FeedPoisonException) ex).errorCode())
        .isEqualTo(DlqErrorCode.UNKNOWN_SELECTION);
  }

  private QuarantineBufferRow bufferRow(long id, String payload) {
    return new QuarantineBufferRow(
        id,
        "vs.soccer.match-events.v1",
        0,
        42L,
        SERIES,
        UUID.randomUUID(),
        2L,
        1,
        payload.getBytes(StandardCharsets.UTF_8),
        "{\"traceparent\":\"00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01\",\"correlation\":\"c\"}",
        "INVALID_JSON",
        true,
        null,
        clock.instant(),
        null,
        null,
        null);
  }

  @Test
  void replayRejectsInvalidPayloadAndLeaseMismatch() {
    assertThatThrownBy(
            () -> service.applyReplay(bufferRow(1, "not-json"), SERIES, UUID.randomUUID()))
        .isInstanceOf(FeedPoisonException.class)
        .extracting(ex -> ((FeedPoisonException) ex).errorCode())
        .isEqualTo(DlqErrorCode.INVALID_JSON);

    UUID leaseToken = UUID.randomUUID();
    MatchRow inProgress = match(1, true, ReplayState.IN_PROGRESS);
    String validOdds =
        "{\"schemaVersion\":1,\"messageId\":\""
            + UUID.randomUUID()
            + "\",\"seriesId\":\"vf-1\",\"sequenceNumber\":2,\"eventType\":\"ODDS\","
            + "\"occurredAt\":\"2026-12-17T12:00:00Z\",\"snapshotType\":\"PRE_MATCH\","
            + "\"validUntil\":\"2026-12-17T12:06:00Z\",\"oddsVersion\":1,"
            + "\"info\":{\"sc\":\"a\",\"co\":\"b\",\"pl\":\"c\",\"plsc\":\"d\"},"
            + "\"markets\":[{\"marketId\":\"1X2\",\"name\":\"R\",\"status\":\"OPEN\","
            + "\"selections\":[{\"selectionCode\":\"HOME\",\"status\":\"OPEN\",\"odds\":\"2.0\"}]}]}";
    when(readModel.lockMatchForUpdate(SERIES)).thenReturn(Optional.empty());
    assertThat(service.applyReplay(bufferRow(2, validOdds), SERIES, leaseToken))
        .isEqualTo(ReplayApplyResult.LEASE_LOST);
    when(readModel.lockMatchForUpdate(SERIES))
        .thenReturn(Optional.of(match(1, false, ReplayState.NONE)));
    assertThat(service.applyReplay(bufferRow(3, validOdds), SERIES, leaseToken))
        .isEqualTo(ReplayApplyResult.LEASE_LOST);
    MatchRow wrongState = match(1, true, ReplayState.IN_PROGRESS);
    when(readModel.lockMatchForUpdate(SERIES)).thenReturn(Optional.of(wrongState));
    assertThat(service.applyReplay(bufferRow(4, validOdds), SERIES, leaseToken))
        .isEqualTo(ReplayApplyResult.LEASE_LOST);
    assertThat(service.applyReplay(bufferRow(5, validOdds), SERIES, null))
        .isEqualTo(ReplayApplyResult.LEASE_LOST);
    assertThat(inProgress).isNotNull();
  }

  @Test
  void replayFencesStaleAndAppliesBufferedRows() {
    UUID leaseToken = UUID.randomUUID();
    MatchRow inProgress = match(1, true, ReplayState.IN_PROGRESS);
    // force lease token deterministic by creating a match with our token
    MatchRow leased =
        new MatchRow(
            SERIES,
            "league",
            "League",
            "Home",
            "Away",
            Instant.parse("2026-12-17T13:30:00Z"),
            1,
            true,
            "INVALID_JSON",
            clock.instant(),
            ReplayState.IN_PROGRESS,
            clock.instant(),
            "owner",
            leaseToken,
            clock.instant().plusSeconds(60),
            clock.instant(),
            clock.instant());
    String oddsPayload =
        "{\"schemaVersion\":1,\"messageId\":\""
            + UUID.randomUUID()
            + "\",\"seriesId\":\"vf-1\",\"sequenceNumber\":2,\"eventType\":\"ODDS\","
            + "\"occurredAt\":\"2026-12-17T12:00:00Z\",\"snapshotType\":\"PRE_MATCH\","
            + "\"validUntil\":\"2026-12-17T12:06:00Z\",\"oddsVersion\":1,"
            + "\"info\":{\"sc\":\"a\",\"co\":\"b\",\"pl\":\"c\",\"plsc\":\"d\"},"
            + "\"markets\":[{\"marketId\":\"1X2\",\"name\":\"R\",\"status\":\"OPEN\","
            + "\"selections\":[{\"selectionCode\":\"HOME\",\"status\":\"OPEN\",\"odds\":\"2.0\"}]}]}";
    QuarantineBufferRow row = bufferRow(1, oddsPayload);
    when(readModel.lockMatchForUpdate(SERIES)).thenReturn(Optional.of(leased));
    when(processed.insertIfAbsent(any(), any(), any(), anyInt(), anyLong(), any()))
        .thenReturn(true);
    when(readModel.lockSelectionsForUpdateOrdered(SERIES)).thenReturn(List.of());
    assertThat(service.applyReplay(row, SERIES, leaseToken)).isEqualTo(ReplayApplyResult.APPLIED);
    verify(readModel)
        .upsertSelection(
            eq(SERIES),
            eq("1X2"),
            eq("R"),
            eq("HOME"),
            eq(SelectionStatus.OPEN),
            any(),
            eq(1L),
            any(),
            eq(2L),
            any());
    verify(readModel).updateLastAppliedSequence(SERIES, 2, clock.instant());
    verify(quarantine).markRowReplayedApplied(1L, "APPLIED", clock.instant());

    // fenced stale sequence
    MatchRow lastTwo =
        new MatchRow(
            SERIES,
            "league",
            "League",
            "Home",
            "Away",
            Instant.parse("2026-12-17T13:30:00Z"),
            2,
            true,
            "INVALID_JSON",
            clock.instant(),
            ReplayState.IN_PROGRESS,
            clock.instant(),
            "owner",
            leaseToken,
            clock.instant().plusSeconds(60),
            clock.instant(),
            clock.instant());
    when(readModel.lockMatchForUpdate(SERIES)).thenReturn(Optional.of(lastTwo));
    assertThat(service.applyReplay(row, SERIES, leaseToken)).isEqualTo(ReplayApplyResult.FENCED);
    verify(quarantine).markRowReplayedApplied(1L, "FENCED", clock.instant());

    // gap is deterministic poison
    MatchRow lastZero =
        new MatchRow(
            SERIES,
            "league",
            "League",
            "Home",
            "Away",
            Instant.parse("2026-12-17T13:30:00Z"),
            0,
            true,
            "INVALID_JSON",
            clock.instant(),
            ReplayState.IN_PROGRESS,
            clock.instant(),
            "owner",
            leaseToken,
            clock.instant().plusSeconds(60),
            clock.instant(),
            clock.instant());
    when(readModel.lockMatchForUpdate(SERIES)).thenReturn(Optional.of(lastZero));
    assertThatThrownBy(() -> service.applyReplay(row, SERIES, leaseToken))
        .isInstanceOf(FeedPoisonException.class)
        .extracting(ex -> ((FeedPoisonException) ex).errorCode())
        .isEqualTo(DlqErrorCode.SEMANTIC_VALIDATION_ERROR);

    // duplicate marker -> FENCED
    when(readModel.lockMatchForUpdate(SERIES)).thenReturn(Optional.of(leased));
    when(processed.insertIfAbsent(any(), any(), any(), anyInt(), anyLong(), any()))
        .thenReturn(false);
    assertThat(service.applyReplay(row, SERIES, leaseToken)).isEqualTo(ReplayApplyResult.FENCED);
    assertThat(inProgress).isNotNull();
  }

  @Test
  void replayAppliesFixtureAndResult() {
    UUID leaseToken = UUID.randomUUID();
    MatchRow leased =
        new MatchRow(
            SERIES,
            "league",
            "League",
            "Home",
            "Away",
            Instant.parse("2026-12-17T13:30:00Z"),
            0,
            true,
            "INVALID_JSON",
            clock.instant(),
            ReplayState.IN_PROGRESS,
            clock.instant(),
            "owner",
            leaseToken,
            clock.instant().plusSeconds(60),
            clock.instant(),
            clock.instant());
    String fixturePayload =
        "{\"schemaVersion\":1,\"messageId\":\""
            + UUID.randomUUID()
            + "\",\"seriesId\":\"vf-1\",\"sequenceNumber\":1,\"eventType\":\"FIXTURE\","
            + "\"occurredAt\":\"2026-12-17T12:00:00Z\",\"competitionId\":\"league\","
            + "\"competitionName\":\"League\",\"homeTeam\":\"Home\",\"awayTeam\":\"Away\","
            + "\"kickoffAt\":\"2026-12-17T13:30:00Z\"}";
    when(readModel.lockMatchForUpdate(SERIES)).thenReturn(Optional.of(leased));
    when(processed.insertIfAbsent(any(), any(), any(), anyInt(), anyLong(), any()))
        .thenReturn(true);
    assertThat(service.applyReplay(bufferRow(1, fixturePayload), SERIES, leaseToken))
        .isEqualTo(ReplayApplyResult.APPLIED);
    verify(readModel)
        .updateFixture(
            eq(SERIES),
            eq("league"),
            eq("League"),
            eq("Home"),
            eq("Away"),
            any(),
            eq(1L),
            eq(clock.instant()));

    UUID selectionId = UUID.randomUUID();
    MatchRow leasedTwo =
        new MatchRow(
            SERIES,
            "league",
            "League",
            "Home",
            "Away",
            Instant.parse("2026-12-17T13:30:00Z"),
            2,
            true,
            "INVALID_JSON",
            clock.instant(),
            ReplayState.IN_PROGRESS,
            clock.instant(),
            "owner",
            leaseToken,
            clock.instant().plusSeconds(60),
            clock.instant(),
            clock.instant());
    String resultPayload =
        "{\"schemaVersion\":1,\"messageId\":\""
            + UUID.randomUUID()
            + "\",\"seriesId\":\"vf-1\",\"sequenceNumber\":3,\"eventType\":\"RESULT\","
            + "\"occurredAt\":\"2026-12-17T15:00:00Z\",\"results\":[{\"marketId\":\"1X2\","
            + "\"selectionCode\":\"HOME\",\"result\":\"VOID\",\"partial\":false}]}";
    when(readModel.lockMatchForUpdate(SERIES)).thenReturn(Optional.of(leasedTwo));
    when(readModel.lockSelectionsForUpdateOrdered(SERIES))
        .thenReturn(List.of(selection("HOME", selectionId)));
    when(readModel.insertResultOnce(any())).thenReturn(true);
    assertThat(service.applyReplay(bufferRow(2, resultPayload), SERIES, leaseToken))
        .isEqualTo(ReplayApplyResult.APPLIED);
    verify(betStateMachine)
        .settleOpenBetsForSelection(
            eq(selectionId), eq(SelectionResultValue.VOID), eq(clock.instant()), any());
  }
}
