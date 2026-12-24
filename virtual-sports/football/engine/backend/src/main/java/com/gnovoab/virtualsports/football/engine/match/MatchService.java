package com.gnovoab.virtualsports.football.engine.match;

import com.gnovoab.virtualsports.football.engine.league.FixtureSchedule;
import com.gnovoab.virtualsports.football.engine.league.SchedulerProperties;
import com.gnovoab.virtualsports.football.engine.match.persistence.MarketRepository;
import com.gnovoab.virtualsports.football.engine.match.persistence.MarketRepository.StoredMarket;
import com.gnovoab.virtualsports.football.engine.match.persistence.MatchRepository;
import com.gnovoab.virtualsports.football.engine.match.persistence.SelectionRepository;
import com.gnovoab.virtualsports.football.engine.match.persistence.SelectionRepository.StoredSelection;
import com.gnovoab.virtualsports.football.engine.match.persistence.SelectionResultRepository;
import com.gnovoab.virtualsports.football.engine.match.persistence.SelectionResultRepository.StoredSelectionResult;
import com.gnovoab.virtualsports.football.engine.match.simulation.MatchSimulationResult;
import com.gnovoab.virtualsports.football.engine.match.simulation.MatchSimulator;
import com.gnovoab.virtualsports.football.engine.match.simulation.SelectionOutcomeResolver;
import com.gnovoab.virtualsports.football.engine.odds.OddsCalculator;
import com.gnovoab.virtualsports.football.engine.odds.OddsQuote;
import com.gnovoab.virtualsports.football.engine.odds.OddsSnapshotFactory;
import com.gnovoab.virtualsports.football.engine.outbox.MessageIds;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxAppender;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxEventType;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxHeaders;
import com.gnovoab.virtualsports.football.engine.outbox.TraceHeadersFactory;
import com.gnovoab.virtualsports.football.engine.outbox.payload.FixtureEventPayload;
import com.gnovoab.virtualsports.football.engine.outbox.payload.OddsContextInfo;
import com.gnovoab.virtualsports.football.engine.outbox.payload.OddsMarket;
import com.gnovoab.virtualsports.football.engine.outbox.payload.ResultEventPayload;
import com.gnovoab.virtualsports.football.engine.outbox.payload.SelectionResultOutcome;
import com.gnovoab.virtualsports.football.engine.shared.PostgresAdvisoryLocks;
import com.gnovoab.virtualsports.football.engine.simulation.SeedDerivation;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Match creation, single-writer lease fencing, deterministic pre-match pricing and result closure.
 * Every state change and its outbox row commit in one transaction.
 */
@Service
public class MatchService implements MatchSchedulingPort {

  private final JdbcClient jdbcClient;
  private final MatchRepository matchRepository;
  private final MarketRepository marketRepository;
  private final SelectionRepository selectionRepository;
  private final SelectionResultRepository selectionResultRepository;
  private final OutboxAppender outboxAppender;
  private final OddsCalculator oddsCalculator;
  private final OddsSnapshotFactory oddsSnapshotFactory;
  private final MatchSimulator matchSimulator;
  private final SelectionOutcomeResolver outcomeResolver;
  private final TraceHeadersFactory traceHeadersFactory;
  private final SchedulerProperties properties;
  private final FixtureSchedule fixtureSchedule;

  public MatchService(
      JdbcClient jdbcClient,
      MatchRepository matchRepository,
      MarketRepository marketRepository,
      SelectionRepository selectionRepository,
      SelectionResultRepository selectionResultRepository,
      OutboxAppender outboxAppender,
      OddsCalculator oddsCalculator,
      OddsSnapshotFactory oddsSnapshotFactory,
      MatchSimulator matchSimulator,
      SelectionOutcomeResolver outcomeResolver,
      TraceHeadersFactory traceHeadersFactory,
      SchedulerProperties properties,
      FixtureSchedule fixtureSchedule) {
    this.jdbcClient = jdbcClient;
    this.matchRepository = matchRepository;
    this.marketRepository = marketRepository;
    this.selectionRepository = selectionRepository;
    this.selectionResultRepository = selectionResultRepository;
    this.outboxAppender = outboxAppender;
    this.oddsCalculator = oddsCalculator;
    this.oddsSnapshotFactory = oddsSnapshotFactory;
    this.matchSimulator = matchSimulator;
    this.outcomeResolver = outcomeResolver;
    this.traceHeadersFactory = traceHeadersFactory;
    this.properties = properties;
    this.fixtureSchedule = fixtureSchedule;
  }

  /**
   * Creates the fixture for a schedule slot if absent. A transaction-scoped advisory lock keyed by
   * (league, slot) plus the unique (league_id, scheduled_kickoff) constraint prevent two racing
   * schedulers from creating duplicate fixtures; only the creator inserts state + FIXTURE row and
   * owns the initial lease.
   */
  @Transactional
  @Override
  public FixtureCreationResult createFixtureIfAbsent(FixtureCreationRequest request) {
    long lockKey =
        SeedDerivation.deriveLong(
            "fixture-creation", request.leagueId().toString(), request.kickoff().toString());
    PostgresAdvisoryLocks.acquireXactLock(jdbcClient, lockKey);
    if (matchRepository.existsByLeagueAndKickoff(request.leagueId(), request.kickoff())) {
      return new FixtureCreationResult(false, null, null);
    }
    String seriesId = fixtureSchedule.seriesIdFor(request.kickoff());
    String rngSeed =
        Long.toString(SeedDerivation.deriveLong("match-seed", request.competitionId(), seriesId));
    TeamCatalog.Teams teams = TeamCatalog.pick(seriesId);
    UUID leaseToken = UUID.randomUUID();
    Match match =
        new Match(
            seriesId,
            request.leagueId(),
            request.competitionId(),
            request.competitionName(),
            teams.homeTeam(),
            teams.awayTeam(),
            request.kickoff(),
            request.kickoff(),
            MatchState.SCHEDULED,
            rngSeed,
            0L,
            properties.replicaId(),
            leaseToken,
            request.now().plusSeconds(properties.leaseTtlSeconds()),
            request.now(),
            request.now());
    matchRepository.insert(match);
    OutboxHeaders headers = traceHeadersFactory.currentHeaders();
    outboxAppender.append(
        OutboxEventType.FIXTURE,
        seriesId,
        leaseToken,
        request.now(),
        headers,
        (sequence, messageId) ->
            new FixtureEventPayload(
                1,
                messageId.toString(),
                seriesId,
                sequence,
                OutboxEventType.FIXTURE,
                request.now(),
                request.competitionId(),
                request.competitionName(),
                teams.homeTeam(),
                teams.awayTeam(),
                request.kickoff()));
    return new FixtureCreationResult(true, seriesId, leaseToken);
  }

  @Transactional
  @Override
  public List<LeaseClaim> claimDueMatches(Instant now) {
    Instant refreshCutoff = now.minusSeconds(properties.oddsRefreshSeconds());
    Instant resultCutoff =
        now.minusSeconds(Math.multiplyExact(properties.matchDurationMinutes(), 60L));
    return matchRepository
        .claimDueMatches(
            now,
            now.plusSeconds(Math.multiplyExact(properties.fixtureLeadMinutes(), 60L)),
            refreshCutoff,
            resultCutoff,
            properties.claimBatchSize(),
            properties.replicaId(),
            now.plusSeconds(properties.leaseTtlSeconds()))
        .stream()
        .map(claim -> new LeaseClaim(claim.seriesId(), claim.leaseToken()))
        .toList();
  }

  @Transactional
  @Override
  public boolean renewLease(String seriesId, UUID leaseToken, Instant now) {
    return matchRepository.renewLease(
        seriesId, leaseToken, now, now.plusSeconds(properties.leaseTtlSeconds()));
  }

  @Transactional
  @Override
  public boolean releaseLease(String seriesId, UUID leaseToken) {
    return matchRepository.releaseLease(seriesId, leaseToken);
  }

  /**
   * Fences the lease, locks the match row, and applies the one deterministic transition due at
   * {@code now}. A stale/expired lease token fails the fence and raises before any state or outbox
   * write.
   */
  @Transactional
  @Override
  public boolean progress(String seriesId, UUID leaseToken, Instant now) {
    matchRepository.fenceRow(seriesId, leaseToken, now);
    Match match =
        matchRepository
            .findBySeriesId(seriesId)
            .orElseThrow(() -> new IllegalStateException("Match missing after lease fence"));
    return switch (match.state()) {
      case SCHEDULED -> initializePreMatch(match, leaseToken, now);
      case PRE_MATCH -> advancePreMatch(match, leaseToken, now);
      case CLOSED -> settleMatch(match, leaseToken, now);
      case SETTLED -> false;
    };
  }

  private boolean initializePreMatch(Match match, UUID leaseToken, Instant now) {
    if (now.isBefore(fixtureSchedule.creationDueAt(match.kickoffAt()))) {
      return false;
    }
    OddsQuote quote = oddsCalculator.quote(Long.parseLong(match.rngSeed()));
    Instant validUntil = oddsValidUntil(match, now);
    // A late first progress (at or after kickoff) still publishes ODDS, but never as bettable.
    MarketStatus status = now.isBefore(match.kickoffAt()) ? MarketStatus.OPEN : MarketStatus.CLOSED;
    UUID marketId = UUID.randomUUID();
    marketRepository.insert(
        marketId,
        match.seriesId(),
        MarketCatalog.MARKET_1X2_CODE,
        MarketCatalog.MARKET_1X2_NAME,
        status,
        1,
        now);
    List<StoredSelection> selections = new ArrayList<>();
    for (int index = 0; index < MarketCatalog.SELECTION_CODES.size(); index++) {
      String selectionCode = MarketCatalog.SELECTION_CODES.get(index);
      UUID selectionId = UUID.randomUUID();
      BigDecimal odds = quote.oddsFor(selectionCode);
      selectionRepository.insert(
          selectionId,
          marketId,
          selectionCode,
          status,
          odds,
          1L,
          validUntil,
          index,
          now);
      selections.add(
          new StoredSelection(
              selectionId,
              marketId,
              selectionCode,
              status,
              odds,
              1L,
              validUntil,
              index));
    }
    matchRepository.transitionState(
        match.seriesId(), leaseToken, MatchState.SCHEDULED, MatchState.PRE_MATCH, now);
    appendOdds(
        match,
        MarketCatalog.MARKET_1X2_CODE,
        MarketCatalog.MARKET_1X2_NAME,
        status,
        selections,
        1L,
        validUntil,
        now,
        leaseToken);
    return true;
  }

  private boolean advancePreMatch(Match match, UUID leaseToken, Instant now) {
    if (!now.isBefore(match.kickoffAt())) {
      return closePreMatch(match, leaseToken, now);
    }
    Instant dueAt = match.updatedAt().plusSeconds(properties.oddsRefreshSeconds());
    if (now.isBefore(dueAt)) {
      return false;
    }
    StoredMarket market =
        marketRepository
            .findBySeriesId(match.seriesId())
            .orElseThrow(() -> new IllegalStateException("Pre-match market is missing"));
    List<StoredSelection> selections = selectionRepository.findByMarketIdOrdered(market.id());
    if (selections.isEmpty()) {
      throw new IllegalStateException("Pre-match selections are missing");
    }
    Map<String, BigDecimal> currentOdds = new HashMap<>();
    long currentVersion = 1L;
    for (StoredSelection selection : selections) {
      currentOdds.put(selection.selectionCode(), selection.oddsValue());
      currentVersion = Math.max(currentVersion, selection.oddsVersion());
    }
    OddsQuote quote = oddsCalculator.quote(Long.parseLong(match.rngSeed()));
    long newVersion = oddsSnapshotFactory.nextVersion(currentVersion, currentOdds, quote);
    Instant validUntil = oddsValidUntil(match, now);
    List<StoredSelection> updated = new ArrayList<>();
    for (StoredSelection selection : selections) {
      BigDecimal newOdds = quote.oddsFor(selection.selectionCode());
      selectionRepository.updateOdds(
          selection.id(), newOdds, newVersion, validUntil, MarketStatus.OPEN, now);
      updated.add(
          new StoredSelection(
              selection.id(),
              selection.marketId(),
              selection.selectionCode(),
              MarketStatus.OPEN,
              newOdds,
              newVersion,
              validUntil,
              selection.displayOrder()));
    }
    matchRepository.transitionState(
        match.seriesId(), leaseToken, MatchState.PRE_MATCH, MatchState.PRE_MATCH, now);
    appendOdds(
        match,
        market.marketCode(),
        market.name(),
        market.status(),
        updated,
        newVersion,
        validUntil,
        now,
        leaseToken);
    return true;
  }

  private boolean closePreMatch(Match match, UUID leaseToken, Instant now) {
    StoredMarket market =
        marketRepository
            .findBySeriesId(match.seriesId())
            .orElseThrow(() -> new IllegalStateException("Pre-match market is missing"));
    marketRepository.updateStatus(market.id(), MarketStatus.CLOSED, now);
    selectionRepository.closeByMarketId(market.id(), now);
    matchRepository.transitionState(
        match.seriesId(), leaseToken, MatchState.PRE_MATCH, MatchState.CLOSED, now);
    return true;
  }

  private boolean settleMatch(Match match, UUID leaseToken, Instant now) {
    Instant resultDueAt =
        match.kickoffAt().plusSeconds(Math.multiplyExact(properties.matchDurationMinutes(), 60L));
    if (now.isBefore(resultDueAt)) {
      return false;
    }
    StoredMarket market =
        marketRepository
            .findBySeriesId(match.seriesId())
            .orElseThrow(() -> new IllegalStateException("Closed market is missing"));
    List<StoredSelection> selections = selectionRepository.findByMarketIdOrdered(market.id());
    Map<UUID, StoredSelectionResult> existing = new HashMap<>();
    for (StoredSelectionResult result :
        selectionResultRepository.findBySeriesId(match.seriesId())) {
      existing.put(result.selectionId(), result);
    }
    MatchSimulationResult simulation = matchSimulator.simulate(Long.parseLong(match.rngSeed()));
    OutboxHeaders headers = traceHeadersFactory.currentHeaders();
    OutboxAppender.SequenceAllocation allocation =
        outboxAppender.allocate(OutboxEventType.RESULT, match.seriesId(), leaseToken, now);
    List<SelectionResultOutcome> outcomes = new ArrayList<>();
    for (StoredSelection selection : selections) {
      StoredSelectionResult persisted = existing.get(selection.id());
      SelectionResultValue value;
      boolean partial;
      if (persisted != null) {
        value = persisted.result();
        partial = persisted.partial();
      } else {
        value = outcomeResolver.resolve(selection.selectionCode(), simulation);
        partial = false;
        selectionResultRepository.insertOnce(
            selection.id(),
            value,
            false,
            now,
            allocation.sequenceNumber(),
            MessageIds.forSelectionResult(allocation.messageId(), selection.selectionCode()));
      }
      outcomes.add(
          new SelectionResultOutcome(
              market.marketCode(), selection.selectionCode(), value, partial));
    }
    matchRepository.transitionState(
        match.seriesId(), leaseToken, MatchState.CLOSED, MatchState.SETTLED, now);
    ResultEventPayload payload =
        new ResultEventPayload(
            1,
            allocation.messageId().toString(),
            match.seriesId(),
            allocation.sequenceNumber(),
            OutboxEventType.RESULT,
            now,
            outcomes);
    outboxAppender.appendAllocated(
        OutboxEventType.RESULT, match.seriesId(), leaseToken, now, headers, allocation, payload);
    return true;
  }

  private Instant oddsValidUntil(Match match, Instant now) {
    Instant validity = now.plusSeconds(properties.oddsValiditySeconds());
    if (match.kickoffAt().isAfter(now) && validity.isAfter(match.kickoffAt())) {
      return match.kickoffAt();
    }
    return validity;
  }

  private void appendOdds(
      Match match,
      String marketCode,
      String marketName,
      MarketStatus marketStatus,
      List<StoredSelection> selections,
      long oddsVersion,
      Instant validUntil,
      Instant now,
      UUID leaseToken) {
    OddsContextInfo info = oddsSnapshotFactory.info(match.competitionId(), match.rngSeed());
    List<OddsSnapshotFactory.SelectionOdds> selectionOdds =
        selections.stream()
            .map(selection ->
                new OddsSnapshotFactory.SelectionOdds(
                    selection.selectionCode(), selection.status(), selection.oddsValue()))
            .toList();
    List<OddsMarket> markets =
        oddsSnapshotFactory.marketSnapshot(marketCode, marketName, marketStatus, selectionOdds);
    OutboxHeaders headers = traceHeadersFactory.currentHeaders();
    outboxAppender.append(
        OutboxEventType.ODDS,
        match.seriesId(),
        leaseToken,
        now,
        headers,
        (sequence, messageId) ->
            oddsSnapshotFactory.buildPayload(
                match.seriesId(),
                sequence,
                messageId.toString(),
                now,
                validUntil,
                oddsVersion,
                info,
                markets));
  }
}
