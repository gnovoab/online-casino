package com.gnovoab.virtualsports.football.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.engine.league.FixtureSchedule;
import com.gnovoab.virtualsports.football.engine.league.LeagueScheduler;
import com.gnovoab.virtualsports.football.engine.league.LeagueService;
import com.gnovoab.virtualsports.football.engine.match.MatchSchedulingPort.FixtureCreationRequest;
import com.gnovoab.virtualsports.football.engine.match.MatchSchedulingPort.FixtureCreationResult;
import com.gnovoab.virtualsports.football.engine.match.MatchSchedulingPort.LeaseClaim;
import com.gnovoab.virtualsports.football.engine.match.MatchService;
import com.gnovoab.virtualsports.football.engine.match.SelectionResultValue;
import com.gnovoab.virtualsports.football.engine.match.persistence.SelectionResultRepository;
import com.gnovoab.virtualsports.football.engine.match.simulation.MatchSimulationResult;
import com.gnovoab.virtualsports.football.engine.match.simulation.MatchSimulator;
import com.gnovoab.virtualsports.football.engine.match.simulation.SelectionOutcomeResolver;
import com.gnovoab.virtualsports.football.engine.outbox.LeaseLostException;
import com.gnovoab.virtualsports.football.engine.snapshot.SnapshotQueryService;
import com.gnovoab.virtualsports.football.engine.testsupport.MutableClock;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    properties = {
      "spring.flyway.user=test",
      "spring.flyway.password=test",
      "engine.scheduler.enabled=false",
      "engine.relay.enabled=false"
    })
@Import(EngineFeedLifecycleIntegrationTest.ClockOverride.class)
@Testcontainers
@DisplayName("Engine Feed Lifecycle — scheduler, fenced lease, outbox atomicity, golden replay")
class EngineFeedLifecycleIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  private static final Instant T0 = Instant.parse("2026-12-17T12:00:00Z");
  private static final Instant T1 = T0.plusSeconds(30);
  private static final Instant KICKOFF = Instant.parse("2026-12-17T13:30:00Z");
  private static final Instant RESULT_AT = KICKOFF.plusSeconds(90 * 60);
  private static final MutableClock CLOCK = new MutableClock(T0);

  @TestConfiguration(proxyBeanMethods = false)
  static class ClockOverride {
    @Bean
    @Primary
    Clock testClock() {
      return CLOCK;
    }
  }

  private LeagueScheduler scheduler;
  @Autowired private Clock clock;
  @Autowired private LeagueService leagueService;
  @Autowired private MatchService matchService;
  @Autowired private SelectionResultRepository selectionResultRepository;
  @Autowired private MatchSimulator matchSimulator;
  @Autowired private FixtureSchedule fixtureSchedule;
  @Autowired private SnapshotQueryService snapshotQueryService;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private JsonMapper jsonMapper;

  @BeforeEach
  void resetDatabaseAndClock() {
    truncateAll();
    CLOCK.set(T0);
    scheduler = new LeagueScheduler(clock, leagueService, matchService, fixtureSchedule);
  }

  private void truncateAll() {
    jdbcTemplate.execute(
        "TRUNCATE TABLE outbox_events, selection_results, selections, markets, matches, leagues"
            + " RESTART IDENTITY CASCADE");
  }

  private String firstSeriesId() {
    return fixtureSchedule.seriesIdFor(KICKOFF);
  }

  private List<String> outboxTypes(String seriesId) {
    return jdbcTemplate.queryForList(
        "SELECT event_type FROM outbox_events WHERE series_id = ? ORDER BY id",
        String.class,
        seriesId);
  }

  private List<Long> outboxSequences(String seriesId) {
    return jdbcTemplate.queryForList(
        "SELECT sequence_number FROM outbox_events WHERE series_id = ? ORDER BY id",
        Long.class,
        seriesId);
  }

  private long lastSequenceNumber(String seriesId) {
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT last_sequence_number FROM matches WHERE series_id = ?", Long.class, seriesId));
  }

  private static long number(Map<String, Object> row, String column) {
    return ((Number) Objects.requireNonNull(row.get(column))).longValue();
  }

  private static Instant timestamp(Map<String, Object> row, String column) {
    return ((Timestamp) Objects.requireNonNull(row.get(column))).toInstant();
  }

  private static UUID uuid(Map<String, Object> row, String column) {
    return (UUID) Objects.requireNonNull(row.get(column));
  }

  private static String expectedOutcome(String code, MatchSimulationResult simulation) {
    return new SelectionOutcomeResolver().resolve(code, simulation).name();
  }

  @Test
  @DisplayName(
      "creates fixture + pre-match odds, refreshes odds, closes at kickoff, settles with RESULT")
  void drivesFullSlice1Lifecycle() {
    scheduler.tick();

    String seriesId = firstSeriesId();
    Map<String, Object> matchAfterCreate =
        jdbcTemplate.queryForMap("SELECT * FROM matches WHERE series_id = ?", seriesId);
    assertThat(matchAfterCreate.get("state")).isEqualTo("PRE_MATCH");
    assertThat(matchAfterCreate.get("competition_id")).isEqualTo("virtual-league-s1");
    assertThat(matchAfterCreate.get("competition_name"))
        .isEqualTo("Virtual Soccer League — Slice 1");
    assertThat(matchAfterCreate.get("home_team")).isNotNull();
    assertThat(matchAfterCreate.get("away_team")).isNotNull();
    assertThat(number(matchAfterCreate, "last_sequence_number")).isEqualTo(2L);
    assertThat(matchAfterCreate.get("lease_owner")).isNull();
    assertThat(matchAfterCreate.get("lease_token")).isNull();
    assertThat(matchAfterCreate.get("lease_expires_at")).isNull();
    assertThat(outboxTypes(seriesId)).containsExactly("FIXTURE", "ODDS");
    assertThat(outboxSequences(seriesId)).containsExactly(1L, 2L);

    Map<String, Object> market =
        jdbcTemplate.queryForMap("SELECT * FROM markets WHERE series_id = ?", seriesId);
    assertThat(market.get("market_code")).isEqualTo("1X2");
    assertThat(market.get("status")).isEqualTo("OPEN");
    UUID marketId = uuid(market, "id");
    List<Map<String, Object>> selections =
        jdbcTemplate.queryForList(
            "SELECT * FROM selections WHERE market_id = ? ORDER BY display_order", marketId);
    assertThat(selections)
        .extracting(row -> row.get("selection_code"))
        .containsExactly("HOME", "DRAW", "AWAY");
    assertThat(selections)
        .allSatisfy(row -> {
          assertThat(row.get("status")).isEqualTo("OPEN");
          assertThat(number(row, "odds_version")).isEqualTo(1L);
        });
    Instant initialValidUntil = timestamp(selections.get(0), "valid_until");

    CLOCK.set(T1);
    scheduler.tick();

    Map<String, Object> matchAfterRefresh =
        jdbcTemplate.queryForMap("SELECT * FROM matches WHERE series_id = ?", seriesId);
    assertThat(matchAfterRefresh.get("state")).isEqualTo("PRE_MATCH");
    assertThat(number(matchAfterRefresh, "last_sequence_number")).isEqualTo(3L);
    assertThat(outboxTypes(seriesId)).containsExactly("FIXTURE", "ODDS", "ODDS");
    assertThat(outboxSequences(seriesId)).containsExactly(1L, 2L, 3L);
    List<Map<String, Object>> refreshedSelections =
        jdbcTemplate.queryForList(
            "SELECT * FROM selections WHERE market_id = ? ORDER BY display_order", marketId);
    assertThat(refreshedSelections)
        .allSatisfy(row -> assertThat(number(row, "odds_version")).isEqualTo(1L));
    assertThat(timestamp(refreshedSelections.get(0), "valid_until")).isAfter(initialValidUntil);

    CLOCK.set(KICKOFF);
    scheduler.tick();

    Map<String, Object> matchAfterKickoff =
        jdbcTemplate.queryForMap("SELECT * FROM matches WHERE series_id = ?", seriesId);
    assertThat(matchAfterKickoff.get("state")).isEqualTo("CLOSED");
    assertThat(number(matchAfterKickoff, "last_sequence_number")).isEqualTo(3L);
    assertThat(outboxTypes(seriesId)).containsExactly("FIXTURE", "ODDS", "ODDS");
    assertThat(
            Objects.requireNonNull(
                jdbcTemplate.queryForObject(
                    "SELECT status FROM markets WHERE series_id = ?", String.class, seriesId)))
        .isEqualTo("CLOSED");
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT status FROM selections WHERE market_id = ?", String.class, marketId))
        .containsOnly("CLOSED");

    CLOCK.set(RESULT_AT);
    scheduler.tick();

    Map<String, Object> matchAfterResult =
        jdbcTemplate.queryForMap("SELECT * FROM matches WHERE series_id = ?", seriesId);
    assertThat(matchAfterResult.get("state")).isEqualTo("SETTLED");
    assertThat(number(matchAfterResult, "last_sequence_number")).isEqualTo(4L);
    assertThat(outboxTypes(seriesId)).containsExactly("FIXTURE", "ODDS", "ODDS", "RESULT");
    assertThat(outboxSequences(seriesId)).containsExactly(1L, 2L, 3L, 4L);

    List<Map<String, Object>> results =
        jdbcTemplate.queryForList(
            "SELECT r.selection_id, s.selection_code, r.result, r.partial, r.sequence_number"
                + " FROM selection_results r JOIN selections s ON s.id = r.selection_id"
                + " JOIN markets m ON m.id = s.market_id WHERE m.series_id = ?"
                + " ORDER BY s.display_order",
            seriesId);
    assertThat(results)
        .extracting(row -> row.get("selection_code"))
        .containsExactly("HOME", "DRAW", "AWAY");
    assertThat(results)
        .allSatisfy(row -> {
          assertThat(row.get("result")).isIn("WON", "LOST", "VOID");
          assertThat(row.get("partial")).isEqualTo(false);
          assertThat(number(row, "sequence_number")).isEqualTo(4L);
        });
    MatchSimulationResult simulation =
        matchSimulator.simulate(Long.parseLong(String.valueOf(matchAfterResult.get("rng_seed"))));
    assertThat(results)
        .extracting(row -> row.get("result"))
        .containsExactly(
            expectedOutcome("HOME", simulation),
            expectedOutcome("DRAW", simulation),
            expectedOutcome("AWAY", simulation));

    var snapshot = snapshotQueryService.getMatchSnapshot(seriesId).snapshot();
    assertThat(snapshot.lastSequenceNumber()).isEqualTo(4L);
    assertThat(snapshot.markets()).hasSize(1);
    assertThat(snapshot.markets().get(0).status().name()).isEqualTo("CLOSED");
    assertThat(snapshot.markets().get(0).selections())
        .allSatisfy(selection -> {
          assertThat(selection.status().name()).isEqualTo("CLOSED");
          assertThat(selection.result()).isNotNull();
          assertThat(Objects.requireNonNull(selection.result()).sequenceNumber()).isEqualTo(4L);
        });
  }

  @Test
  @DisplayName("crash between fixture creation and progress: recovery after kickoff is never OPEN")
  void recoveryAfterKickoffPublishesClosedOddsAndStillSettles() {
    UUID leagueId = UUID.randomUUID();
    insertLeague(leagueId, "virtual-league-s1");
    matchService.createFixtureIfAbsent(
        new FixtureCreationRequest(
            leagueId, "virtual-league-s1", "Virtual Soccer League — Slice 1", KICKOFF, T0));
    String seriesId = firstSeriesId();

    CLOCK.set(KICKOFF.plusSeconds(30));
    scheduler.tick();

    assertThat(outboxTypes(seriesId)).containsExactly("FIXTURE", "ODDS");
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT status FROM markets WHERE series_id = ?", String.class, seriesId))
        .containsExactly("CLOSED");
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT s.status FROM selections s JOIN markets m ON m.id = s.market_id"
                    + " WHERE m.series_id = ?",
                String.class,
                seriesId))
        .hasSize(3)
        .containsOnly("CLOSED");
    String odds =
        Objects.requireNonNull(
            jdbcTemplate.queryForObject(
                "SELECT payload::text FROM outbox_events"
                    + " WHERE series_id = ? AND event_type = 'ODDS'",
                String.class,
                seriesId));
    assertThat(odds).contains("CLOSED").doesNotContain("OPEN");

    CLOCK.set(KICKOFF.plusSeconds(60));
    scheduler.tick();
    CLOCK.set(RESULT_AT);
    scheduler.tick();

    assertThat(outboxTypes(seriesId)).containsExactly("FIXTURE", "ODDS", "RESULT");
    assertThat(outboxSequences(seriesId)).containsExactly(1L, 2L, 3L);
  }

  @Test
  @DisplayName("result rows are insert-once and a settled match never changes or republishes")
  void resultRowsAreIrreversible() {
    scheduler.tick();
    CLOCK.set(KICKOFF);
    scheduler.tick();
    CLOCK.set(RESULT_AT);
    scheduler.tick();

    String seriesId = firstSeriesId();
    Map<String, Object> homeSelection =
        jdbcTemplate.queryForMap(
            "SELECT s.id, r.result FROM selections s JOIN markets m ON m.id = s.market_id"
                + " JOIN selection_results r ON r.selection_id = s.id"
                + " WHERE m.series_id = ? AND s.selection_code = 'HOME'",
            seriesId);
    UUID selectionId = uuid(homeSelection, "id");
    String originalResult = (String) homeSelection.get("result");
    String opposite = "WON".equals(originalResult) ? "LOST" : "WON";

    boolean inserted =
        selectionResultRepository.insertOnce(
            selectionId,
            SelectionResultValue.valueOf(opposite),
            true,
            RESULT_AT.plusSeconds(5),
            99L,
            UUID.randomUUID());

    assertThat(inserted).isFalse();
    Map<String, Object> after =
        jdbcTemplate.queryForMap(
            "SELECT result, partial, sequence_number FROM selection_results WHERE selection_id = ?",
            selectionId);
    assertThat(after.get("result")).isEqualTo(originalResult);
    assertThat(after.get("partial")).isEqualTo(false);
    assertThat(number(after, "sequence_number")).isEqualTo(3L);

    CLOCK.set(RESULT_AT.plusSeconds(1000));
    scheduler.tick();
    assertThat(outboxTypes(seriesId)).containsExactly("FIXTURE", "ODDS", "RESULT");
    assertThat(
            Objects.requireNonNull(
                jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM selection_results r"
                        + " JOIN selections s ON s.id = r.selection_id"
                        + " JOIN markets m ON m.id = s.market_id WHERE m.series_id = ?",
                    Integer.class,
                    seriesId)))
        .isEqualTo(3);

    assertThatThrownBy(() -> matchService.progress(seriesId, UUID.randomUUID(), CLOCK.instant()))
        .isInstanceOf(LeaseLostException.class);
  }

  @Test
  @DisplayName("racing scheduler instances create exactly one fixture and one FIXTURE event")
  void fixtureCreationRaceIsSerialized() throws Exception {
    UUID leagueId = UUID.randomUUID();
    insertLeague(leagueId, "virtual-league-s1");
    FixtureCreationRequest request =
        new FixtureCreationRequest(
            leagueId, "virtual-league-s1", "Virtual Soccer League — Slice 1", KICKOFF, T0);

    List<FixtureCreationResult> results =
        runConcurrently(
            List.of(
                () -> matchService.createFixtureIfAbsent(request),
                () -> matchService.createFixtureIfAbsent(request)));

    assertThat(results.stream().filter(FixtureCreationResult::created)).hasSize(1);
    assertThat(results.stream().filter(result -> !result.created())).hasSize(1);
    assertThat(
            Objects.requireNonNull(
                jdbcTemplate.queryForObject("SELECT count(*) FROM matches", Integer.class)))
        .isEqualTo(1);
    assertThat(
            Objects.requireNonNull(
                jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM outbox_events WHERE event_type = 'FIXTURE'",
                    Integer.class)))
        .isEqualTo(1);
  }

  private void insertLeague(UUID leagueId, String code) {
    jdbcTemplate.update(
        "INSERT INTO leagues (id, code, name, season, status, created_at)"
            + " VALUES (?, ?, 'Virtual Soccer League — Slice 1', '2026', 'ACTIVE', ?)",
        leagueId,
        code,
        Timestamp.from(T0));
  }

  @Test
  @DisplayName("claiming is single-winner and stale/fenced writers write zero rows and no events")
  void leaseClaimAndFencing() throws Exception {
    scheduler.tick();
    String seriesId = firstSeriesId();
    CLOCK.set(T1);
    Instant now = T1;

    List<List<LeaseClaim>> claimBatches =
        runConcurrently(
            List.of(
                () -> matchService.claimDueMatches(now), () -> matchService.claimDueMatches(now)));
    List<LeaseClaim> claims = new ArrayList<>();
    for (List<LeaseClaim> batch : claimBatches) {
      claims.addAll(batch);
    }
    assertThat(claims).hasSize(1);
    UUID token1 = claims.get(0).leaseToken();
    assertThat(claims.get(0).seriesId()).isEqualTo(seriesId);

    UUID token2 = UUID.randomUUID();
    jdbcTemplate.update(
        "UPDATE matches SET lease_owner = 'other', lease_token = ?, lease_expires_at = ?"
            + " WHERE series_id = ?",
        token2,
        Timestamp.from(now.plusSeconds(30)),
        seriesId);

    assertThatThrownBy(() -> matchService.progress(seriesId, token1, now))
        .isInstanceOf(LeaseLostException.class);
    assertThat(matchService.renewLease(seriesId, token1, now)).isFalse();
    assertThat(outboxTypes(seriesId)).containsExactly("FIXTURE", "ODDS");
    assertThat(lastSequenceNumber(seriesId)).isEqualTo(2L);

    assertThat(matchService.renewLease(seriesId, token2, now)).isTrue();
    assertThat(matchService.progress(seriesId, token2, now)).isTrue();
    assertThat(outboxTypes(seriesId)).containsExactly("FIXTURE", "ODDS", "ODDS");
    assertThat(matchService.releaseLease(seriesId, token2)).isTrue();
    assertThat(matchService.releaseLease(seriesId, token2)).isFalse();

    UUID token3 = UUID.randomUUID();
    jdbcTemplate.update(
        "UPDATE matches SET lease_owner = 'other', lease_token = ?, lease_expires_at = ?"
            + " WHERE series_id = ?",
        token3,
        Timestamp.from(now.minusSeconds(1)),
        seriesId);
    assertThatThrownBy(() -> matchService.progress(seriesId, token3, now.plusSeconds(60)))
        .isInstanceOf(LeaseLostException.class);
  }

  @Test
  @DisplayName("outbox insert failure rolls back selection odds and state atomically")
  void outboxFailureRollsBackState() {
    scheduler.tick();
    String seriesId = firstSeriesId();
    Map<String, Object> market =
        jdbcTemplate.queryForMap("SELECT id FROM markets WHERE series_id = ?", seriesId);
    UUID marketId = uuid(market, "id");
    Instant initialValidUntil =
        Objects.requireNonNull(
                jdbcTemplate.queryForObject(
                    "SELECT valid_until FROM selections WHERE market_id = ?"
                        + " ORDER BY display_order LIMIT 1",
                    Timestamp.class,
                    marketId))
            .toInstant();
    CLOCK.set(T1);

    jdbcTemplate.update(
        "INSERT INTO outbox_events (topic, message_key, series_id, event_type, schema_version,"
            + " sequence_number, message_id, payload, headers, created_at)"
            + " VALUES ('vs.soccer.match-events.v1', ?, ?, 'ODDS', 1, 3, ?, CAST('{}' AS jsonb),"
            + " CAST(? AS jsonb), ?)",
        seriesId,
        seriesId,
        UUID.randomUUID(),
        "{\"traceparent\":\"00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01\"}",
        Timestamp.from(T1));

    scheduler.tick();

    assertThat(lastSequenceNumber(seriesId)).isEqualTo(2L);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT lease_token FROM matches WHERE series_id = ?", UUID.class, seriesId))
        .isNull();
    assertThat(
            Objects.requireNonNull(
                    jdbcTemplate.queryForObject(
                        "SELECT valid_until FROM selections WHERE market_id = ?"
                            + " ORDER BY display_order LIMIT 1",
                        Timestamp.class,
                        marketId))
                .toInstant())
        .isEqualTo(initialValidUntil);
    assertThat(
            Objects.requireNonNull(
                jdbcTemplate.queryForObject("SELECT count(*) FROM outbox_events", Integer.class)))
        .isEqualTo(3);

    jdbcTemplate.update(
        "DELETE FROM outbox_events WHERE series_id = ? AND sequence_number = 3", seriesId);
    scheduler.tick();
    assertThat(outboxTypes(seriesId)).containsExactly("FIXTURE", "ODDS", "ODDS");
  }

  @Test
  @DisplayName("claimDueMatches skips future SCHEDULED rows until their creation lead opens")
  void claimDueMatchesRespectsCreationLeadWindow() {
    UUID leagueId = UUID.randomUUID();
    insertLeague(leagueId, "virtual-league-s1");
    Instant futureKickoff = Instant.parse("2026-12-18T15:00:00Z");
    jdbcTemplate.update(
        "INSERT INTO matches (series_id, league_id, competition_id, competition_name,"
            + " home_team, away_team, scheduled_kickoff, kickoff_at, state, rng_seed,"
            + " created_at, updated_at) VALUES (?, ?, ?, ?, 'A', 'B', ?, ?, 'SCHEDULED', '7', ?, ?)",
        "vf-future-001",
        leagueId,
        "virtual-league-s1",
        "Virtual Soccer League — Slice 1",
        Timestamp.from(futureKickoff),
        Timestamp.from(futureKickoff),
        Timestamp.from(T0),
        Timestamp.from(T0));

    assertThat(matchService.claimDueMatches(T0)).isEmpty();

    List<LeaseClaim> claims = matchService.claimDueMatches(futureKickoff.minusSeconds(5400));
    assertThat(claims).extracting(LeaseClaim::seriesId).contains("vf-future-001");
  }

  @Test
  @DisplayName("golden replay with the same seed/Clock/league state is byte-identical")
  void goldenReplayIsByteIdentical() {
    String firstRunPayloads = runDeterministicScenarioAndCapturePayloads();
    String firstRunSnapshot = runDeterministicScenarioAndCaptureSnapshot();
    String secondRunPayloads = runDeterministicScenarioAndCapturePayloads();
    String secondRunSnapshot = runDeterministicScenarioAndCaptureSnapshot();

    assertThat(secondRunPayloads).isEqualTo(firstRunPayloads).isNotBlank();
    assertThat(secondRunSnapshot).isEqualTo(firstRunSnapshot).isNotBlank();
  }

  private String runDeterministicScenarioAndCapturePayloads() {
    runDeterministicScenario();
    List<String> payloads =
        jdbcTemplate.queryForList(
            "SELECT payload::text FROM outbox_events ORDER BY id", String.class);
    return String.join("\n", payloads);
  }

  private String runDeterministicScenarioAndCaptureSnapshot() {
    runDeterministicScenario();
    return jsonMapper.writeValueAsString(snapshotQueryService.listActive(null, null));
  }

  private void runDeterministicScenario() {
    truncateAll();
    CLOCK.set(T0);
    scheduler.tick();
    CLOCK.set(T1);
    scheduler.tick();
    CLOCK.set(KICKOFF);
    scheduler.tick();
    CLOCK.set(RESULT_AT);
    scheduler.tick();
  }

  private <T> List<T> runConcurrently(List<Callable<T>> tasks) throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
    CountDownLatch ready = new CountDownLatch(tasks.size());
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<T>> futures = new ArrayList<>();
      for (Callable<T> task : tasks) {
        futures.add(
            pool.submit(() -> {
              ready.countDown();
              start.await(5, TimeUnit.SECONDS);
              return task.call();
            }));
      }
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      List<T> results = new ArrayList<>();
      for (Future<T> future : futures) {
        results.add(future.get(15, TimeUnit.SECONDS));
      }
      return results;
    } finally {
      pool.shutdownNow();
    }
  }
}
