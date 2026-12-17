package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetStateMachine;
import com.gnovoab.virtualsports.football.sportsbook.feed.DlqErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedEvent;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedPoisonException;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedRecordContext;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedTraceHeaders;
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
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Fast local transaction applying validated feed events with zero HTTP/Kafka producer calls. Lock
 * order is matches -> market_selections (ORDER BY id) -> selection_results -> bets (ORDER BY id) ->
 * settlement_outbox. Poison is signaled via {@link FeedPoisonException}; transient DB/lock errors
 * propagate without quarantine.
 */
@Service
public class FeedApplyService {

  private final MatchReadModelService readModel;
  private final ProcessedFeedMessagesRepository processed;
  private final QuarantineService quarantineService;
  private final BetStateMachine betStateMachine;
  private final FeedEventParser parser;
  private final OpsAlert opsAlert;
  private final Clock clock;
  private final JsonMapper jsonMapper;

  public FeedApplyService(
      MatchReadModelService readModel,
      ProcessedFeedMessagesRepository processed,
      QuarantineService quarantineService,
      BetStateMachine betStateMachine,
      FeedEventParser parser,
      OpsAlert opsAlert,
      Clock clock,
      JsonMapper jsonMapper) {
    this.readModel = readModel;
    this.processed = processed;
    this.quarantineService = quarantineService;
    this.betStateMachine = betStateMachine;
    this.parser = parser;
    this.opsAlert = opsAlert;
    this.clock = clock;
    this.jsonMapper = jsonMapper;
  }

  @Transactional
  public ApplyOutcome applyLive(FeedEvent event, FeedRecordContext context) {
    Instant now = clock.instant();
    String seriesId = event.seriesId();
    Optional<MatchRow> matchOpt = readModel.lockMatchForUpdate(seriesId);
    if (event instanceof FixtureEvent fixture) {
      return applyLiveFixture(fixture, context, matchOpt, now);
    }
    MatchRow match =
        matchOpt.orElseThrow(() ->
            new FeedPoisonException(
                DlqErrorCode.SEMANTIC_VALIDATION_ERROR,
                event.messageId(),
                event.sequenceNumber(),
                event.schemaVersion(),
                seriesId));
    if (match.quarantined() || match.replayState() != ReplayState.NONE) {
      buffer(event, context, now);
      return ApplyOutcome.BUFFERED;
    }
    if (event.sequenceNumber() <= match.lastAppliedSequence()) {
      recordMarker(event, context, now);
      return ApplyOutcome.FENCED;
    }
    if (event.sequenceNumber() > match.lastAppliedSequence() + 1L) {
      throw new SequenceGapException(
          seriesId, match.lastAppliedSequence() + 1L, event.sequenceNumber());
    }
    if (!processed.insertIfAbsent(
        event.messageId(),
        seriesId,
        event.sequenceNumber(),
        context.partition(),
        context.offset(),
        now)) {
      return ApplyOutcome.DUPLICATE_NOOP;
    }
    if (event instanceof OddsEvent odds) {
      applyOdds(odds, now);
    } else if (event instanceof ResultEvent result) {
      applyResult(result, walletContext(context), now);
    }
    return ApplyOutcome.APPLIED;
  }

  private ApplyOutcome applyLiveFixture(
      FixtureEvent fixture, FeedRecordContext context, Optional<MatchRow> existing, Instant now) {
    if (existing.isEmpty()) {
      if (!processed.insertIfAbsent(
          fixture.messageId(),
          fixture.seriesId(),
          fixture.sequenceNumber(),
          context.partition(),
          context.offset(),
          now)) {
        return ApplyOutcome.DUPLICATE_NOOP;
      }
      readModel.insertMatch(
          new MatchRow(
              fixture.seriesId(),
              fixture.competitionId(),
              fixture.competitionName(),
              fixture.homeTeam(),
              fixture.awayTeam(),
              fixture.kickoffAt(),
              1L,
              false,
              null,
              null,
              ReplayState.NONE,
              null,
              null,
              null,
              null,
              now,
              now));
      return ApplyOutcome.APPLIED;
    }
    MatchRow match = existing.get();
    if (match.quarantined() || match.replayState() != ReplayState.NONE) {
      buffer(fixture, context, now);
      return ApplyOutcome.BUFFERED;
    }
    if (fixture.sequenceNumber() <= match.lastAppliedSequence()) {
      recordMarker(fixture, context, now);
      return ApplyOutcome.FENCED;
    }
    if (fixture.sequenceNumber() > match.lastAppliedSequence() + 1L) {
      throw new SequenceGapException(
          fixture.seriesId(), match.lastAppliedSequence() + 1L, fixture.sequenceNumber());
    }
    if (!processed.insertIfAbsent(
        fixture.messageId(),
        fixture.seriesId(),
        fixture.sequenceNumber(),
        context.partition(),
        context.offset(),
        now)) {
      return ApplyOutcome.DUPLICATE_NOOP;
    }
    readModel.updateFixture(
        fixture.seriesId(),
        fixture.competitionId(),
        fixture.competitionName(),
        fixture.homeTeam(),
        fixture.awayTeam(),
        fixture.kickoffAt(),
        fixture.sequenceNumber(),
        now);
    return ApplyOutcome.APPLIED;
  }

  private void buffer(FeedEvent event, FeedRecordContext context, Instant now) {
    quarantineService.bufferEvent(
        context.topic(),
        context.partition(),
        context.offset(),
        event.seriesId(),
        event.messageId(),
        event.sequenceNumber(),
        event.schemaVersion(),
        context.payload(),
        context.headersJson(),
        now);
  }

  private void recordMarker(FeedEvent event, FeedRecordContext context, Instant now) {
    processed.insertIfAbsent(
        event.messageId(),
        event.seriesId(),
        event.sequenceNumber(),
        context.partition(),
        context.offset(),
        now);
  }

  private WalletCallContext walletContext(FeedRecordContext context) {
    return new WalletCallContext(
        context.correlationId(), context.traceParent(), context.traceState());
  }

  private void applyOdds(OddsEvent event, Instant now) {
    String seriesId = event.seriesId();
    List<MarketSelectionRow> existing = readModel.lockSelectionsForUpdateOrdered(seriesId);
    Map<String, MarketSelectionRow> existingByKey = new LinkedHashMap<>();
    for (MarketSelectionRow row : existing) {
      existingByKey.put(key(row.marketId(), row.selectionCode()), row);
    }
    Set<String> presentKeys = new HashSet<>();
    for (OddsEvent.MarketSnapshot market : event.markets()) {
      for (OddsEvent.SelectionSnapshot selection : market.selections()) {
        String key = key(market.marketId(), selection.selectionCode());
        presentKeys.add(key);
        SelectionStatus effectiveStatus =
            selection.status() != SelectionStatus.OPEN ? selection.status() : market.status();
        readModel.upsertSelection(
            seriesId,
            market.marketId(),
            market.name(),
            selection.selectionCode(),
            effectiveStatus,
            selection.odds(),
            event.oddsVersion(),
            event.validUntil(),
            event.sequenceNumber(),
            now);
      }
    }
    for (Map.Entry<String, MarketSelectionRow> entry : existingByKey.entrySet()) {
      if (!presentKeys.contains(entry.getKey())) {
        readModel.markSelectionSuspended(entry.getValue().id(), event.sequenceNumber(), now);
        opsAlert.warn("ODDS_OMITTED_SELECTION", seriesId);
      }
    }
    readModel.updateLastAppliedSequence(seriesId, event.sequenceNumber(), now);
  }

  private void applyResult(ResultEvent event, WalletCallContext walletContext, Instant now) {
    String seriesId = event.seriesId();
    List<MarketSelectionRow> existing = readModel.lockSelectionsForUpdateOrdered(seriesId);
    Map<String, MarketSelectionRow> byKey = new LinkedHashMap<>();
    for (MarketSelectionRow row : existing) {
      byKey.put(key(row.marketId(), row.selectionCode()), row);
    }
    for (ResultEvent.SelectionOutcome outcome : event.results()) {
      MarketSelectionRow selection = byKey.get(key(outcome.marketId(), outcome.selectionCode()));
      if (selection == null) {
        throw new FeedPoisonException(
            DlqErrorCode.UNKNOWN_SELECTION,
            event.messageId(),
            event.sequenceNumber(),
            event.schemaVersion(),
            seriesId);
      }
    }
    for (ResultEvent.SelectionOutcome outcome : event.results()) {
      MarketSelectionRow selection =
          java.util.Objects.requireNonNull(
              byKey.get(key(outcome.marketId(), outcome.selectionCode())));
      boolean inserted =
          readModel.insertResultOnce(
              new SelectionResultRow(
                  selection.id(),
                  outcome.result(),
                  outcome.partial(),
                  now,
                  event.sequenceNumber(),
                  event.messageId()));
      if (inserted) {
        betStateMachine.settleOpenBetsForSelection(
            selection.id(), outcome.result(), now, walletContext);
      }
    }
    readModel.updateLastAppliedSequence(seriesId, event.sequenceNumber(), now);
  }

  /**
   * Applies one buffered row during replay in its own short transaction. Uses the same parser and
   * apply pipeline as live consumption; processes the trigger row too. Throws {@link
   * FeedPoisonException} on a deterministic failure (transaction rolls back; worker records
   * FAILED/reset in a separate transaction).
   */
  @Transactional
  public ReplayApplyResult applyReplay(QuarantineBufferRow row, String seriesId, UUID leaseToken) {
    Instant now = clock.instant();
    FeedEvent event = parser.parse(seriesId, row.payload());
    Optional<MatchRow> matchOpt = readModel.lockMatchForUpdate(seriesId);
    if (matchOpt.isEmpty()) {
      return ReplayApplyResult.LEASE_LOST;
    }
    MatchRow match = matchOpt.get();
    if (!match.quarantined()
        || match.replayState() != ReplayState.IN_PROGRESS
        || match.replayLeaseToken() == null
        || !match.replayLeaseToken().equals(leaseToken)) {
      return ReplayApplyResult.LEASE_LOST;
    }
    if (event.sequenceNumber() <= match.lastAppliedSequence()) {
      processed.insertIfAbsent(
          event.messageId(),
          seriesId,
          event.sequenceNumber(),
          row.partition(),
          row.kafkaOffset(),
          now);
      quarantineService.markRowReplayedApplied(row.id(), "FENCED", now);
      return ReplayApplyResult.FENCED;
    }
    if (event.sequenceNumber() > match.lastAppliedSequence() + 1L) {
      throw new FeedPoisonException(
          DlqErrorCode.SEMANTIC_VALIDATION_ERROR,
          event.messageId(),
          event.sequenceNumber(),
          event.schemaVersion(),
          seriesId);
    }
    if (!processed.insertIfAbsent(
        event.messageId(),
        seriesId,
        event.sequenceNumber(),
        row.partition(),
        row.kafkaOffset(),
        now)) {
      quarantineService.markRowReplayedApplied(row.id(), "FENCED", now);
      return ReplayApplyResult.FENCED;
    }
    FeedTraceHeaders traceHeaders = FeedTraceHeaders.fromJson(row.headersJson(), jsonMapper);
    WalletCallContext walletContext =
        new WalletCallContext(
            traceHeaders.correlationId(), traceHeaders.traceParent(), traceHeaders.traceState());
    if (event instanceof FixtureEvent fixture) {
      readModel.updateFixture(
          fixture.seriesId(),
          fixture.competitionId(),
          fixture.competitionName(),
          fixture.homeTeam(),
          fixture.awayTeam(),
          fixture.kickoffAt(),
          fixture.sequenceNumber(),
          now);
    } else if (event instanceof OddsEvent odds) {
      applyOdds(odds, now);
    } else if (event instanceof ResultEvent result) {
      applyResult(result, walletContext, now);
    }
    quarantineService.markRowReplayedApplied(row.id(), "APPLIED", now);
    return ReplayApplyResult.APPLIED;
  }

  private static String key(String marketId, String selectionCode) {
    return marketId + "|" + selectionCode;
  }
}
