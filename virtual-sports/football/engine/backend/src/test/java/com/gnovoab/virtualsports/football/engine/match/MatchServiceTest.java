package com.gnovoab.virtualsports.football.engine.match;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.engine.league.FixtureSchedule;
import com.gnovoab.virtualsports.football.engine.league.SchedulerProperties;
import com.gnovoab.virtualsports.football.engine.match.MatchSchedulingPort.FixtureCreationRequest;
import com.gnovoab.virtualsports.football.engine.match.MatchSchedulingPort.FixtureCreationResult;
import com.gnovoab.virtualsports.football.engine.match.MatchSchedulingPort.LeaseClaim;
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
import com.gnovoab.virtualsports.football.engine.outbox.OutboxAppender;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxAppender.SequenceAllocation;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxEvent;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxEventType;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxHeaders;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxPayloadFactory;
import com.gnovoab.virtualsports.football.engine.outbox.TraceHeadersFactory;
import com.gnovoab.virtualsports.football.engine.outbox.payload.FixtureEventPayload;
import com.gnovoab.virtualsports.football.engine.outbox.payload.OddsEventPayload;
import com.gnovoab.virtualsports.football.engine.outbox.payload.ResultEventPayload;
import com.gnovoab.virtualsports.football.engine.outbox.payload.SelectionResultOutcome;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.simple.JdbcClient;

@DisplayName("MatchService — fixture creation, lease fencing, deterministic lifecycle transitions")
class MatchServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");
  private static final Instant KICKOFF = Instant.parse("2026-12-17T13:30:00Z");
  private static final String SERIES = "vf-20261217-010";
  private static final String SEED = "42";
  private static final UUID LEASE = UUID.randomUUID();
  private static final UUID MESSAGE_ID = UUID.fromString("3fa85f64-5717-4562-b3fc-2c963f66afa6");
  private static final OutboxHeaders HEADERS = new TraceHeadersFactory(null).currentHeaders();
  private static final OddsQuote QUOTE =
      new OddsQuote(new BigDecimal("2.10"), new BigDecimal("3.40"), new BigDecimal("3.25"));

  private JdbcClient jdbcClient;
  private MatchRepository matchRepository;
  private MarketRepository marketRepository;
  private SelectionRepository selectionRepository;
  private SelectionResultRepository selectionResultRepository;
  private OutboxAppender outboxAppender;
  private OddsCalculator oddsCalculator;
  private MatchSimulator matchSimulator;
  private MatchService service;

  @BeforeEach
  void setUp() {
    jdbcClient = mock(JdbcClient.class, org.mockito.Answers.RETURNS_DEEP_STUBS);
    matchRepository = mock(MatchRepository.class);
    marketRepository = mock(MarketRepository.class);
    selectionRepository = mock(SelectionRepository.class);
    selectionResultRepository = mock(SelectionResultRepository.class);
    outboxAppender = mock(OutboxAppender.class);
    oddsCalculator = mock(OddsCalculator.class);
    matchSimulator = mock(MatchSimulator.class);
    when(oddsCalculator.quote(42L)).thenReturn(QUOTE);
    service =
        new MatchService(
            jdbcClient,
            matchRepository,
            marketRepository,
            selectionRepository,
            selectionResultRepository,
            outboxAppender,
            oddsCalculator,
            new OddsSnapshotFactory(),
            matchSimulator,
            new SelectionOutcomeResolver(),
            new TraceHeadersFactory(null),
            new SchedulerProperties(false, "engine-local", 90, 90, 30, 30, 60, 10, 1000),
            new FixtureSchedule(90, 90));
  }

  private static Match match(MatchState state, Instant kickoff, Instant updatedAt) {
    return new Match(
        SERIES,
        UUID.randomUUID(),
        "virtual-league-s1",
        "Virtual Soccer League — Slice 1",
        "Northbridge FC",
        "Riverside Athletic",
        kickoff,
        kickoff,
        state,
        SEED,
        2L,
        null,
        null,
        null,
        NOW,
        updatedAt);
  }

  private static StoredMarket market() {
    return new StoredMarket(
        UUID.randomUUID(), SERIES, "1X2", "Match Result (1X2)", MarketStatus.OPEN, 1);
  }

  private static List<StoredSelection> selections(
      UUID marketId, BigDecimal home, BigDecimal draw, BigDecimal away) {
    return List.of(
        new StoredSelection(
            UUID.randomUUID(),
            marketId,
            "HOME",
            MarketStatus.OPEN,
            home,
            1L,
            NOW.plusSeconds(60),
            0),
        new StoredSelection(
            UUID.randomUUID(),
            marketId,
            "DRAW",
            MarketStatus.OPEN,
            draw,
            1L,
            NOW.plusSeconds(60),
            1),
        new StoredSelection(
            UUID.randomUUID(),
            marketId,
            "AWAY",
            MarketStatus.OPEN,
            away,
            1L,
            NOW.plusSeconds(60),
            2));
  }

  private static OutboxEvent outboxEvent(OutboxEventType type, long sequence) {
    return new OutboxEvent(
        sequence,
        "vs.soccer.match-events.v1",
        SERIES,
        SERIES,
        type,
        1,
        sequence,
        MESSAGE_ID,
        "{}",
        HEADERS,
        NOW,
        null,
        0);
  }

  private void stubFenceAndMatch(Match match) {
    when(matchRepository.findBySeriesId(SERIES)).thenReturn(Optional.of(match));
  }

  @Test
  @DisplayName(
      "createFixtureIfAbsent creates SCHEDULED match, advisory lock, and FIXTURE outbox row")
  void createsFixture() {
    when(matchRepository.existsByLeagueAndKickoff(any(), any())).thenReturn(false);
    ArgumentCaptor<OutboxPayloadFactory> payloadFactory =
        ArgumentCaptor.forClass(OutboxPayloadFactory.class);
    when(outboxAppender.append(
            eq(OutboxEventType.FIXTURE),
            eq(SERIES),
            any(),
            eq(NOW),
            any(),
            payloadFactory.capture()))
        .thenAnswer(invocation -> outboxEvent(OutboxEventType.FIXTURE, 1));
    UUID leagueId = UUID.randomUUID();

    FixtureCreationResult result =
        service.createFixtureIfAbsent(
            new FixtureCreationRequest(
                leagueId, "virtual-league-s1", "Virtual Soccer League — Slice 1", KICKOFF, NOW));

    assertThat(result.created()).isTrue();
    assertThat(result.seriesId()).isEqualTo(SERIES);
    assertThat(result.leaseToken()).isNotNull();
    verify(jdbcClient).sql(contains("pg_advisory_xact_lock"));
    ArgumentCaptor<Match> inserted = ArgumentCaptor.forClass(Match.class);
    verify(matchRepository).insert(inserted.capture());
    assertThat(inserted.getValue().state()).isEqualTo(MatchState.SCHEDULED);
    assertThat(inserted.getValue().lastSequenceNumber()).isZero();
    assertThat(inserted.getValue().leagueId()).isEqualTo(leagueId);
    assertThat(inserted.getValue().competitionId()).isEqualTo("virtual-league-s1");
    assertThat(inserted.getValue().homeTeam())
        .isNotBlank()
        .isNotEqualTo(inserted.getValue().awayTeam());
    assertThat(inserted.getValue().leaseOwner()).isEqualTo("engine-local");
    assertThat(inserted.getValue().leaseToken()).isEqualTo(result.leaseToken());
    assertThat(inserted.getValue().leaseExpiresAt()).isEqualTo(NOW.plusSeconds(30));
    Object payload = payloadFactory.getValue().build(1L, MESSAGE_ID);
    assertThat(payload).isInstanceOf(FixtureEventPayload.class);
    FixtureEventPayload fixture = (FixtureEventPayload) payload;
    assertThat(fixture.seriesId()).isEqualTo(SERIES);
    assertThat(fixture.sequenceNumber()).isEqualTo(1);
    assertThat(fixture.kickoffAt()).isEqualTo(KICKOFF);
    assertThat(fixture.occurredAt()).isEqualTo(NOW);
  }

  @Test
  @DisplayName("createFixtureIfAbsent is a no-op when the slot fixture already exists")
  void existingFixtureIsNoOp() {
    when(matchRepository.existsByLeagueAndKickoff(any(), any())).thenReturn(true);

    FixtureCreationResult result =
        service.createFixtureIfAbsent(
            new FixtureCreationRequest(
                UUID.randomUUID(),
                "virtual-league-s1",
                "Virtual Soccer League — Slice 1",
                KICKOFF,
                NOW));

    assertThat(result.created()).isFalse();
    assertThat(result.seriesId()).isNull();
    assertThat(result.leaseToken()).isNull();
    verify(jdbcClient).sql(contains("pg_advisory_xact_lock"));
    verify(matchRepository, never()).insert(any());
    verify(outboxAppender, never()).append(any(), anyString(), any(), any(), any(), any());
  }

  @Test
  @DisplayName("claimDueMatches maps repository claims with bounded refresh/result cutoffs")
  void claimsDueMatches() {
    UUID token = UUID.randomUUID();
    when(matchRepository.claimDueMatches(
            eq(NOW),
            eq(NOW.plusSeconds(5400)),
            eq(NOW.minusSeconds(30)),
            eq(NOW.minusSeconds(5400)),
            eq(10),
            eq("engine-local"),
            eq(NOW.plusSeconds(30))))
        .thenReturn(List.of(new MatchRepository.LeaseClaim(SERIES, token)));

    List<LeaseClaim> claims = service.claimDueMatches(NOW);

    assertThat(claims).containsExactly(new LeaseClaim(SERIES, token));
  }

  @Test
  @DisplayName("renewLease and releaseLease delegate their boolean outcomes")
  void delegatesLeaseRenewalAndRelease() {
    UUID token = UUID.randomUUID();
    when(matchRepository.renewLease(SERIES, token, NOW, NOW.plusSeconds(30)))
        .thenReturn(true, false);
    when(matchRepository.releaseLease(SERIES, token)).thenReturn(true, false);

    assertThat(service.renewLease(SERIES, token, NOW)).isTrue();
    assertThat(service.renewLease(SERIES, token, NOW)).isFalse();
    assertThat(service.releaseLease(SERIES, token)).isTrue();
    assertThat(service.releaseLease(SERIES, token)).isFalse();
  }

  @Test
  @DisplayName("progress scheduled initializes PRE_MATCH market, selections, and ODDS seq 2")
  void initializesPreMatch() {
    stubFenceAndMatch(match(MatchState.SCHEDULED, KICKOFF, NOW));
    when(matchRepository.findBySeriesId(SERIES))
        .thenReturn(Optional.of(match(MatchState.SCHEDULED, KICKOFF, NOW)));
    ArgumentCaptor<OutboxPayloadFactory> payloadFactory =
        ArgumentCaptor.forClass(OutboxPayloadFactory.class);
    when(outboxAppender.append(
            eq(OutboxEventType.ODDS),
            eq(SERIES),
            eq(LEASE),
            eq(NOW),
            any(),
            payloadFactory.capture()))
        .thenAnswer(invocation -> outboxEvent(OutboxEventType.ODDS, 2));

    boolean progressed = service.progress(SERIES, LEASE, NOW);

    assertThat(progressed).isTrue();
    verify(matchRepository).fenceRow(SERIES, LEASE, NOW);
    verify(marketRepository)
        .insert(
            any(),
            eq(SERIES),
            eq("1X2"),
            eq("Match Result (1X2)"),
            eq(MarketStatus.OPEN),
            eq(1),
            eq(NOW));
    verify(selectionRepository, times(3))
        .insert(
            any(),
            any(),
            anyString(),
            eq(MarketStatus.OPEN),
            any(),
            eq(1L),
            eq(NOW.plusSeconds(60)),
            anyInt(),
            eq(NOW));
    verify(matchRepository)
        .transitionState(SERIES, LEASE, MatchState.SCHEDULED, MatchState.PRE_MATCH, NOW);
    Object payload = payloadFactory.getValue().build(2L, MESSAGE_ID);
    assertThat(payload).isInstanceOf(OddsEventPayload.class);
    OddsEventPayload odds = (OddsEventPayload) payload;
    assertThat(odds.sequenceNumber()).isEqualTo(2);
    assertThat(odds.oddsVersion()).isEqualTo(1L);
    assertThat(odds.validUntil()).isEqualTo(NOW.plusSeconds(60));
    assertThat(odds.markets().get(0).selections())
        .extracting(selection -> selection.odds())
        .containsExactly("2.10", "3.40", "3.25");
  }

  @Test
  @DisplayName("progress scheduled respects the fixture lead window and caps validUntil at kickoff")
  void initializesPreMatchBoundaries() {
    Instant earlyKickoff = NOW.plusSeconds(100 * 60);
    stubFenceAndMatch(match(MatchState.SCHEDULED, earlyKickoff, NOW));
    assertThat(service.progress(SERIES, LEASE, NOW)).isFalse();
    verify(marketRepository, never()).insert(any(), any(), any(), any(), any(), anyInt(), any());

    Instant nearKickoff = NOW.plusSeconds(30);
    stubFenceAndMatch(match(MatchState.SCHEDULED, nearKickoff, NOW));
    when(matchRepository.findBySeriesId(SERIES))
        .thenReturn(Optional.of(match(MatchState.SCHEDULED, nearKickoff, NOW)));
    when(outboxAppender.append(
            eq(OutboxEventType.ODDS), eq(SERIES), eq(LEASE), eq(NOW), any(), any()))
        .thenReturn(outboxEvent(OutboxEventType.ODDS, 2));
    assertThat(service.progress(SERIES, LEASE, NOW)).isTrue();
    verify(selectionRepository, times(3))
        .insert(
            any(),
            any(),
            anyString(),
            eq(MarketStatus.OPEN),
            any(),
            eq(1L),
            eq(nearKickoff),
            anyInt(),
            eq(NOW));
  }

  @Test
  @DisplayName("late first progress at or after kickoff publishes CLOSED rows and a CLOSED ODDS")
  void initializesPreMatchClosedAtOrAfterKickoff() {
    for (Instant kickoff : List.of(NOW, NOW.minusSeconds(1), NOW.minusSeconds(3600))) {
      org.mockito.Mockito.clearInvocations(marketRepository, selectionRepository, matchRepository);
      when(matchRepository.findBySeriesId(SERIES))
          .thenReturn(Optional.of(match(MatchState.SCHEDULED, kickoff, NOW)));
      ArgumentCaptor<OutboxPayloadFactory> payloadFactory =
          ArgumentCaptor.forClass(OutboxPayloadFactory.class);
      when(outboxAppender.append(
              eq(OutboxEventType.ODDS),
              eq(SERIES),
              eq(LEASE),
              eq(NOW),
              any(),
              payloadFactory.capture()))
          .thenAnswer(invocation -> outboxEvent(OutboxEventType.ODDS, 2));

      assertThat(service.progress(SERIES, LEASE, NOW)).isTrue();

      verify(marketRepository)
          .insert(any(), eq(SERIES), any(), any(), eq(MarketStatus.CLOSED), eq(1), eq(NOW));
      verify(selectionRepository, times(3))
          .insert(
              any(),
              any(),
              anyString(),
              eq(MarketStatus.CLOSED),
              any(),
              eq(1L),
              eq(NOW.plusSeconds(60)),
              anyInt(),
              eq(NOW));
      verify(matchRepository)
          .transitionState(SERIES, LEASE, MatchState.SCHEDULED, MatchState.PRE_MATCH, NOW);
      OddsEventPayload odds = (OddsEventPayload) payloadFactory.getValue().build(2L, MESSAGE_ID);
      assertThat(odds.validUntil()).isEqualTo(NOW.plusSeconds(60));
      assertThat(odds.markets().get(0).status()).isEqualTo(MarketStatus.CLOSED);
      assertThat(odds.markets().get(0).selections())
          .hasSize(3)
          .allSatisfy(selection -> assertThat(selection.status()).isEqualTo(MarketStatus.CLOSED));
    }
  }

  @Test
  @DisplayName(
      "progress pre-match refreshes odds only when due and bumps version only when values change")
  void refreshesPreMatchOdds() {
    StoredMarket market = market();
    List<StoredSelection> existing =
        selections(
            market.id(), new BigDecimal("2.10"), new BigDecimal("3.40"), new BigDecimal("3.25"));
    stubFenceAndMatch(match(MatchState.PRE_MATCH, NOW.plusSeconds(3600), NOW));
    when(matchRepository.findBySeriesId(SERIES))
        .thenReturn(
            Optional.of(match(MatchState.PRE_MATCH, NOW.plusSeconds(3600), NOW.minusSeconds(30))));
    when(marketRepository.findBySeriesId(SERIES)).thenReturn(Optional.of(market));
    when(selectionRepository.findByMarketIdOrdered(market.id())).thenReturn(existing);
    ArgumentCaptor<OutboxPayloadFactory> payloadFactory =
        ArgumentCaptor.forClass(OutboxPayloadFactory.class);
    when(outboxAppender.append(
            eq(OutboxEventType.ODDS),
            eq(SERIES),
            eq(LEASE),
            eq(NOW),
            any(),
            payloadFactory.capture()))
        .thenAnswer(invocation -> outboxEvent(OutboxEventType.ODDS, 3));

    assertThat(service.progress(SERIES, LEASE, NOW)).isTrue();

    verify(selectionRepository, times(3))
        .updateOdds(any(), any(), eq(1L), eq(NOW.plusSeconds(60)), eq(MarketStatus.OPEN), eq(NOW));
    verify(matchRepository)
        .transitionState(SERIES, LEASE, MatchState.PRE_MATCH, MatchState.PRE_MATCH, NOW);
    OddsEventPayload payload = (OddsEventPayload) payloadFactory.getValue().build(3L, MESSAGE_ID);
    assertThat(payload.oddsVersion()).isEqualTo(1L);
    assertThat(payload.occurredAt()).isEqualTo(NOW);
  }

  @Test
  @DisplayName("progress pre-match increments oddsVersion when the quote values change")
  void refreshesPreMatchOddsWithChangedQuote() {
    StoredMarket market = market();
    List<StoredSelection> existing =
        selections(
            market.id(), new BigDecimal("2.10"), new BigDecimal("3.40"), new BigDecimal("3.25"));
    OddsQuote moved =
        new OddsQuote(new BigDecimal("2.50"), new BigDecimal("3.10"), new BigDecimal("2.90"));
    when(oddsCalculator.quote(42L)).thenReturn(moved);
    when(matchRepository.findBySeriesId(SERIES))
        .thenReturn(
            Optional.of(match(MatchState.PRE_MATCH, NOW.plusSeconds(3600), NOW.minusSeconds(30))));
    when(marketRepository.findBySeriesId(SERIES)).thenReturn(Optional.of(market));
    when(selectionRepository.findByMarketIdOrdered(market.id())).thenReturn(existing);
    ArgumentCaptor<OutboxPayloadFactory> payloadFactory =
        ArgumentCaptor.forClass(OutboxPayloadFactory.class);
    when(outboxAppender.append(
            eq(OutboxEventType.ODDS),
            eq(SERIES),
            eq(LEASE),
            eq(NOW),
            any(),
            payloadFactory.capture()))
        .thenAnswer(invocation -> outboxEvent(OutboxEventType.ODDS, 3));

    assertThat(service.progress(SERIES, LEASE, NOW)).isTrue();

    verify(selectionRepository, times(3))
        .updateOdds(any(), any(), eq(2L), eq(NOW.plusSeconds(60)), eq(MarketStatus.OPEN), eq(NOW));
    OddsEventPayload payload = (OddsEventPayload) payloadFactory.getValue().build(3L, MESSAGE_ID);
    assertThat(payload.oddsVersion()).isEqualTo(2L);
  }

  @Test
  @DisplayName("progress pre-match is a no-op before refresh is due and fails on missing market")
  void preMatchNotDueAndMissingMarket() {
    stubFenceAndMatch(match(MatchState.PRE_MATCH, NOW.plusSeconds(3600), NOW));
    assertThat(service.progress(SERIES, LEASE, NOW)).isFalse();
    verify(selectionRepository, never()).updateOdds(any(), any(), anyLong(), any(), any(), any());

    when(matchRepository.findBySeriesId(SERIES))
        .thenReturn(
            Optional.of(match(MatchState.PRE_MATCH, NOW.plusSeconds(3600), NOW.minusSeconds(30))));
    when(marketRepository.findBySeriesId(SERIES)).thenReturn(Optional.empty());
    assertThatThrownBy(() -> service.progress(SERIES, LEASE, NOW))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("progress pre-match closes market and selections once kickoff is reached")
  void closesAtKickoff() {
    StoredMarket market = market();
    when(matchRepository.findBySeriesId(SERIES))
        .thenReturn(Optional.of(match(MatchState.PRE_MATCH, NOW, NOW)));
    when(marketRepository.findBySeriesId(SERIES)).thenReturn(Optional.of(market));

    assertThat(service.progress(SERIES, LEASE, NOW)).isTrue();

    verify(marketRepository).updateStatus(market.id(), MarketStatus.CLOSED, NOW);
    verify(selectionRepository).closeByMarketId(market.id(), NOW);
    verify(matchRepository)
        .transitionState(SERIES, LEASE, MatchState.PRE_MATCH, MatchState.CLOSED, NOW);
    verify(outboxAppender, never()).append(any(), anyString(), any(), any(), any(), any());

    when(matchRepository.findBySeriesId(SERIES))
        .thenReturn(Optional.of(match(MatchState.PRE_MATCH, NOW, NOW)));
    when(marketRepository.findBySeriesId(SERIES)).thenReturn(Optional.empty());
    assertThatThrownBy(() -> service.progress(SERIES, LEASE, NOW))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("progress pre-match refresh with missing selections fails loudly")
  void preMatchMissingSelections() {
    StoredMarket market = market();
    when(matchRepository.findBySeriesId(SERIES))
        .thenReturn(
            Optional.of(match(MatchState.PRE_MATCH, NOW.plusSeconds(3600), NOW.minusSeconds(30))));
    when(marketRepository.findBySeriesId(SERIES)).thenReturn(Optional.of(market));
    when(selectionRepository.findByMarketIdOrdered(market.id())).thenReturn(List.of());

    assertThatThrownBy(() -> service.progress(SERIES, LEASE, NOW))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("progress closed settles once result is due with simulated outcomes and RESULT seq")
  void settlesMatch() {
    StoredMarket market = market();
    List<StoredSelection> selections =
        selections(
            market.id(), new BigDecimal("2.10"), new BigDecimal("3.40"), new BigDecimal("3.25"));
    when(matchRepository.findBySeriesId(SERIES))
        .thenReturn(Optional.of(match(MatchState.CLOSED, NOW.minusSeconds(5400), NOW)));
    when(marketRepository.findBySeriesId(SERIES)).thenReturn(Optional.of(market));
    when(selectionRepository.findByMarketIdOrdered(market.id())).thenReturn(selections);
    when(selectionResultRepository.findBySeriesId(SERIES)).thenReturn(List.of());
    when(matchSimulator.simulate(42L)).thenReturn(new MatchSimulationResult(2, 1, false));
    UUID resultMessageId = UUID.randomUUID();
    SequenceAllocation allocation = new SequenceAllocation(4L, resultMessageId);
    when(outboxAppender.allocate(OutboxEventType.RESULT, SERIES, LEASE, NOW))
        .thenReturn(allocation);
    ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
    when(outboxAppender.appendAllocated(
            eq(OutboxEventType.RESULT),
            eq(SERIES),
            eq(LEASE),
            eq(NOW),
            any(),
            eq(allocation),
            payload.capture()))
        .thenAnswer(invocation -> outboxEvent(OutboxEventType.RESULT, 4));

    assertThat(service.progress(SERIES, LEASE, NOW)).isTrue();

    verify(selectionResultRepository, times(3))
        .insertOnce(any(), any(), eq(false), eq(NOW), eq(4L), any());
    verify(matchRepository)
        .transitionState(SERIES, LEASE, MatchState.CLOSED, MatchState.SETTLED, NOW);
    assertThat(payload.getValue()).isInstanceOf(ResultEventPayload.class);
    ResultEventPayload resultPayload = (ResultEventPayload) payload.getValue();
    assertThat(resultPayload.sequenceNumber()).isEqualTo(4);
    assertThat(resultPayload.results())
        .extracting(SelectionResultOutcome::selectionCode, SelectionResultOutcome::result)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("HOME", SelectionResultValue.WON),
            org.assertj.core.groups.Tuple.tuple("DRAW", SelectionResultValue.LOST),
            org.assertj.core.groups.Tuple.tuple("AWAY", SelectionResultValue.LOST));
    assertThat(resultPayload.results())
        .allSatisfy(outcome -> assertThat(outcome.partial()).isFalse());
  }

  @Test
  @DisplayName("progress closed preserves existing results without mutating or overriding them")
  void settlePreservesExistingResults() {
    StoredMarket market = market();
    List<StoredSelection> selections =
        selections(
            market.id(), new BigDecimal("2.10"), new BigDecimal("3.40"), new BigDecimal("3.25"));
    StoredSelection home = selections.get(0);
    when(matchRepository.findBySeriesId(SERIES))
        .thenReturn(Optional.of(match(MatchState.CLOSED, NOW.minusSeconds(5400), NOW)));
    when(marketRepository.findBySeriesId(SERIES)).thenReturn(Optional.of(market));
    when(selectionRepository.findByMarketIdOrdered(market.id())).thenReturn(selections);
    when(selectionResultRepository.findBySeriesId(SERIES))
        .thenReturn(
            List.of(
                new StoredSelectionResult(
                    home.id(), SelectionResultValue.LOST, true, NOW, 3L, UUID.randomUUID())));
    when(matchSimulator.simulate(42L)).thenReturn(new MatchSimulationResult(2, 1, false));
    SequenceAllocation allocation = new SequenceAllocation(4L, UUID.randomUUID());
    when(outboxAppender.allocate(OutboxEventType.RESULT, SERIES, LEASE, NOW))
        .thenReturn(allocation);
    ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
    when(outboxAppender.appendAllocated(
            eq(OutboxEventType.RESULT),
            eq(SERIES),
            eq(LEASE),
            eq(NOW),
            any(),
            eq(allocation),
            payload.capture()))
        .thenAnswer(invocation -> outboxEvent(OutboxEventType.RESULT, 4));

    assertThat(service.progress(SERIES, LEASE, NOW)).isTrue();

    verify(selectionResultRepository, times(2))
        .insertOnce(any(), any(), eq(false), eq(NOW), eq(4L), any());
    ResultEventPayload resultPayload = (ResultEventPayload) payload.getValue();
    assertThat(resultPayload.results().get(0).result()).isEqualTo(SelectionResultValue.LOST);
    assertThat(resultPayload.results().get(0).partial()).isTrue();
  }

  @Test
  @DisplayName("progress closed before result time is a no-op and missing market fails")
  void closedBoundaries() {
    when(matchRepository.findBySeriesId(SERIES))
        .thenReturn(Optional.of(match(MatchState.CLOSED, NOW, NOW)));
    assertThat(service.progress(SERIES, LEASE, NOW)).isFalse();

    when(matchRepository.findBySeriesId(SERIES))
        .thenReturn(Optional.of(match(MatchState.CLOSED, NOW.minusSeconds(5400), NOW)));
    when(marketRepository.findBySeriesId(SERIES)).thenReturn(Optional.empty());
    assertThatThrownBy(() -> service.progress(SERIES, LEASE, NOW))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("configured match duration aligns claim cutoff, settlement boundary, and simulation")
  void configuredDurationAlignsSimulationAndSettlement() {
    SchedulerProperties shortProperties =
        new SchedulerProperties(false, "engine-local", 45, 45, 30, 30, 60, 10, 1000);
    MatchService shortService =
        new MatchService(
            jdbcClient,
            matchRepository,
            marketRepository,
            selectionRepository,
            selectionResultRepository,
            outboxAppender,
            oddsCalculator,
            new OddsSnapshotFactory(),
            matchSimulator,
            new SelectionOutcomeResolver(),
            new TraceHeadersFactory(null),
            shortProperties,
            new FixtureSchedule(
                shortProperties.matchDurationMinutes(), shortProperties.fixtureLeadMinutes()));
    when(matchRepository.claimDueMatches(
            eq(NOW),
            eq(NOW.plusSeconds(2700)),
            eq(NOW.minusSeconds(30)),
            eq(NOW.minusSeconds(2700)),
            eq(10),
            eq("engine-local"),
            eq(NOW.plusSeconds(30))))
        .thenReturn(List.of(new MatchRepository.LeaseClaim(SERIES, LEASE)));
    assertThat(shortService.claimDueMatches(NOW)).containsExactly(new LeaseClaim(SERIES, LEASE));

    StoredMarket market = market();
    List<StoredSelection> selections =
        selections(
            market.id(), new BigDecimal("2.10"), new BigDecimal("3.40"), new BigDecimal("3.25"));
    stubFenceAndMatch(match(MatchState.CLOSED, NOW.minusSeconds(2700), NOW));
    assertThat(shortService.progress(SERIES, LEASE, NOW.minusSeconds(1))).isFalse();

    when(marketRepository.findBySeriesId(SERIES)).thenReturn(Optional.of(market));
    when(selectionRepository.findByMarketIdOrdered(market.id())).thenReturn(selections);
    when(selectionResultRepository.findBySeriesId(SERIES)).thenReturn(List.of());
    when(matchSimulator.simulate(42L)).thenReturn(new MatchSimulationResult(1, 0, false));
    SequenceAllocation allocation = new SequenceAllocation(3L, UUID.randomUUID());
    when(outboxAppender.allocate(OutboxEventType.RESULT, SERIES, LEASE, NOW))
        .thenReturn(allocation);
    when(outboxAppender.appendAllocated(
            eq(OutboxEventType.RESULT),
            eq(SERIES),
            eq(LEASE),
            eq(NOW),
            any(),
            eq(allocation),
            any()))
        .thenReturn(outboxEvent(OutboxEventType.RESULT, 3));

    assertThat(shortService.progress(SERIES, LEASE, NOW)).isTrue();
    verify(matchSimulator).simulate(42L);
  }

  @Test
  @DisplayName("progress settled is a no-op and missing match after fence throws")
  void settledAndMissingMatch() {
    when(matchRepository.findBySeriesId(SERIES))
        .thenReturn(Optional.of(match(MatchState.SETTLED, NOW, NOW)));
    assertThat(service.progress(SERIES, LEASE, NOW)).isFalse();

    when(matchRepository.findBySeriesId(SERIES)).thenReturn(Optional.empty());
    assertThatThrownBy(() -> service.progress(SERIES, LEASE, NOW))
        .isInstanceOf(IllegalStateException.class);
  }
}
