package com.gnovoab.virtualsports.football.sportsbook.readmodel;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.sportsbook.config.FeedProperties;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineBufferRepository;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineMetrics;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineService;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.replay.ClearOutcome;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.replay.ReplayClaimService;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.replay.ReplayRecoveryService;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.flywaydb.core.Flyway;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@DisplayName("Replay lease expiry/NULL reclaim, fencing and concurrent claim isolation")
class ReplayLeaseRecoveryIntegrationTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");
  private static final Duration LEASE_TTL = Duration.ofSeconds(60);

  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  private JdbcClient jdbc;
  private TransactionTemplate transactions;
  private MutableClock clock;
  private MatchReadModelService readModel;
  private ReplayClaimService claimService;
  private ReplayRecoveryService recoveryService;

  @BeforeEach
  void setUp() {
    Flyway.configure()
        .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
        .cleanDisabled(false)
        .load()
        .clean();
    Flyway.configure()
        .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
        .load()
        .migrate();
    DriverManagerDataSource dataSource =
        new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    jdbc = JdbcClient.create(dataSource);
    transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    clock = new MutableClock(NOW);
    readModel =
        new MatchReadModelService(
            new MatchesRepository(jdbc),
            new MarketSelectionsRepository(jdbc),
            new SelectionResultsRepository(jdbc));
    QuarantineBufferRepository buffer = new QuarantineBufferRepository(jdbc);
    QuarantineService quarantineService =
        new QuarantineService(
            readModel, buffer, new QuarantineMetrics(new SimpleMeterRegistry(), buffer));
    recoveryService = new ReplayRecoveryService(readModel, buffer, quarantineService);
    claimService = new ReplayClaimService(readModel, feedProperties(10), clock);
  }

  private static FeedProperties feedProperties(int replayBatchSize) {
    return new FeedProperties(
        "vs.soccer.match-events.v1",
        "vs.soccer.sportsbook.dlq.v1",
        false,
        50,
        1000,
        2000,
        replayBatchSize,
        LEASE_TTL,
        URI.create("http://localhost:8081"),
        false,
        "");
  }

  private void insertMatch(
      String seriesId,
      boolean quarantined,
      ReplayState replayState,
      @Nullable String leaseOwner,
      @Nullable UUID leaseToken,
      @Nullable Instant leaseExpiresAt) {
    jdbc.sql(
            "INSERT INTO matches (series_id, competition_id, competition_name, home_team,"
                + " away_team, kickoff_at, last_applied_sequence, quarantined,"
                + " quarantine_reason, quarantined_at, replay_state, replay_requested_at,"
                + " replay_lease_owner, replay_lease_token, replay_lease_expires_at,"
                + " created_at, updated_at) VALUES (:seriesId, 'league', 'League', 'Home',"
                + " 'Away', :kickoffAt, 0, :quarantined, :reason, :quarantinedAt, :replayState,"
                + " :replayRequestedAt, :leaseOwner, :leaseToken, :leaseExpiresAt, :createdAt,"
                + " :updatedAt)")
        .param("seriesId", seriesId)
        .param("kickoffAt", Timestamp.from(NOW.plusSeconds(3600)))
        .param("quarantined", quarantined)
        .param("reason", quarantined ? "INVALID_JSON" : null)
        .param("quarantinedAt", quarantined ? Timestamp.from(NOW.minusSeconds(120)) : null)
        .param("replayState", replayState.name())
        .param(
            "replayRequestedAt",
            replayState == ReplayState.REQUESTED ? Timestamp.from(NOW.minusSeconds(60)) : null)
        .param("leaseOwner", leaseOwner)
        .param("leaseToken", leaseToken)
        .param("leaseExpiresAt", leaseExpiresAt == null ? null : Timestamp.from(leaseExpiresAt))
        .param("createdAt", Timestamp.from(NOW.minusSeconds(3600)))
        .param("updatedAt", Timestamp.from(NOW.minusSeconds(60)))
        .update();
  }

  private <T> T inTx(Supplier<T> action) {
    return Objects.requireNonNull(transactions.execute(status -> action.get()));
  }

  @Test
  @DisplayName(
      "expired-at-exact-boundary, past-expired, NULL-lease and REQUESTED rows are reclaimed while"
          + " unexpired/clean rows are skipped")
  void expiredBoundaryAndNullLeaseRowsAreReclaimedWithFreshTokens() {
    UUID pastToken = UUID.randomUUID();
    UUID exactToken = UUID.randomUUID();
    UUID freshToken = UUID.randomUUID();
    insertMatch(
        "vf-past", true, ReplayState.IN_PROGRESS, "old-past", pastToken, NOW.minusSeconds(1));
    insertMatch("vf-exact", true, ReplayState.IN_PROGRESS, "old-exact", exactToken, NOW);
    insertMatch("vf-null", true, ReplayState.IN_PROGRESS, null, null, null);
    insertMatch(
        "vf-fresh", true, ReplayState.IN_PROGRESS, "old-fresh", freshToken, NOW.plusSeconds(61));
    insertMatch("vf-requested", true, ReplayState.REQUESTED, null, null, null);
    insertMatch("vf-clean", false, ReplayState.NONE, null, null, null);

    List<MatchRow> firstClaim = inTx(() -> claimService.claim("worker-a"));
    assertThat(firstClaim)
        .extracting(MatchRow::seriesId)
        .containsExactly("vf-exact", "vf-null", "vf-past", "vf-requested");
    assertThat(firstClaim)
        .allSatisfy(row -> {
          assertThat(row.replayState()).isEqualTo(ReplayState.IN_PROGRESS);
          assertThat(row.replayLeaseOwner()).isEqualTo("worker-a");
          assertThat(row.replayLeaseToken()).isNotNull();
          assertThat(row.replayLeaseExpiresAt()).isEqualTo(NOW.plus(LEASE_TTL));
        });
    MatchRow reclaimedExact = row(firstClaim, "vf-exact");
    MatchRow reclaimedNull = row(firstClaim, "vf-null");
    MatchRow reclaimedRequested = row(firstClaim, "vf-requested");
    assertThat(reclaimedExact.replayLeaseToken()).isNotEqualTo(exactToken);
    assertThat(row(firstClaim, "vf-past").replayLeaseToken()).isNotEqualTo(pastToken);
    assertThat(reclaimedNull.replayLeaseToken()).isNotNull();
    assertThat(reclaimedRequested.replayLeaseToken()).isNotNull();

    assertMatch("vf-fresh", ReplayState.IN_PROGRESS, "old-fresh", freshToken, NOW.plusSeconds(61));
    assertMatch("vf-clean", ReplayState.NONE, null, null, null);

    assertThat(inTx(() -> claimService.claim("worker-idle"))).isEmpty();

    // At the exact lease-expiry instant the freshly claimed rows become reclaimable again.
    clock.advance(LEASE_TTL);
    List<MatchRow> secondClaim = inTx(() -> claimService.claim("worker-b"));
    assertThat(secondClaim)
        .extracting(MatchRow::seriesId)
        .containsExactly("vf-exact", "vf-null", "vf-past", "vf-requested");
    assertThat(secondClaim)
        .allSatisfy(row -> {
          assertThat(row.replayLeaseOwner()).isEqualTo("worker-b");
          assertThat(row.replayLeaseExpiresAt()).isEqualTo(NOW.plus(LEASE_TTL).plus(LEASE_TTL));
        });
    assertThat(row(secondClaim, "vf-exact").replayLeaseToken())
        .isNotEqualTo(reclaimedExact.replayLeaseToken());
    assertThat(row(secondClaim, "vf-null").replayLeaseToken())
        .isNotEqualTo(reclaimedNull.replayLeaseToken());
    assertThat(row(secondClaim, "vf-requested").replayLeaseToken())
        .isNotEqualTo(reclaimedRequested.replayLeaseToken());

    // The previous worker's token is fenced after the lease was reclaimed.
    assertThat(
            inTx(() ->
                recoveryService.tryClearQuarantine(
                    "vf-exact",
                    Objects.requireNonNull(reclaimedExact.replayLeaseToken()),
                    clock.instant())))
        .isEqualTo(ClearOutcome.LEASE_LOST);
    assertMatch(
        "vf-exact",
        ReplayState.IN_PROGRESS,
        "worker-b",
        row(secondClaim, "vf-exact").replayLeaseToken(),
        NOW.plus(LEASE_TTL).plus(LEASE_TTL));
  }

  @Test
  @DisplayName("paused-gap NULL lease is reclaimable and stale worker cannot clear/reset/pause")
  void pausedGapReleasesLeaseToNullAndStaleWorkerIsFenced() {
    UUID originalToken = UUID.randomUUID();
    insertMatch(
        "vf-pause", true, ReplayState.IN_PROGRESS, "worker-a", originalToken, NOW.plusSeconds(60));
    insertMatch(
        "vf-clear",
        true,
        ReplayState.IN_PROGRESS,
        "worker-a",
        UUID.randomUUID(),
        NOW.minusSeconds(1));

    assertThat(inTx(() -> recoveryService.pauseReplayForGap("vf-pause", originalToken, NOW)))
        .isTrue();
    assertMatch("vf-pause", ReplayState.IN_PROGRESS, null, null, null);

    List<MatchRow> reclaimed = inTx(() -> claimService.claim("worker-b"));
    assertThat(reclaimed).extracting(MatchRow::seriesId).containsExactly("vf-clear", "vf-pause");
    MatchRow pausedClaim = row(reclaimed, "vf-pause");
    assertThat(pausedClaim.replayLeaseToken()).isNotNull().isNotEqualTo(originalToken);
    assertThat(pausedClaim.replayLeaseOwner()).isEqualTo("worker-b");

    assertThat(inTx(() -> recoveryService.tryClearQuarantine("vf-pause", originalToken, NOW)))
        .isEqualTo(ClearOutcome.LEASE_LOST);
    assertThat(inTx(() -> recoveryService.pauseReplayForGap("vf-pause", originalToken, NOW)))
        .isFalse();
    assertThat(inTx(() -> recoveryService.markFailedAndReset(1L, "vf-pause", originalToken, NOW)))
        .isFalse();
    assertThat(inTx(() -> readModel.clearQuarantineForLease("vf-pause", originalToken, NOW)))
        .isFalse();
    assertThat(inTx(() -> readModel.resetReplayToNoneForLease("vf-pause", originalToken, NOW)))
        .isFalse();
    assertThat(inTx(() -> readModel.releaseReplayLeaseForGap("vf-pause", originalToken, NOW)))
        .isFalse();
    assertMatch(
        "vf-pause",
        ReplayState.IN_PROGRESS,
        "worker-b",
        pausedClaim.replayLeaseToken(),
        NOW.plus(LEASE_TTL));

    MatchRow clearClaim = row(reclaimed, "vf-clear");
    assertThat(
            inTx(() ->
                recoveryService.tryClearQuarantine(
                    "vf-clear", Objects.requireNonNull(clearClaim.replayLeaseToken()), NOW)))
        .isEqualTo(ClearOutcome.CLEARED);
    assertThat(readModel.findMatch("vf-clear").orElseThrow().quarantined()).isFalse();
    assertMatch("vf-clear", ReplayState.NONE, null, null, null);
  }

  @Test
  @DisplayName("concurrent claims isolate rows and batch limits only claim at most batchSize")
  void concurrentClaimsIsolateRowsAndRespectBatchBoundary() throws Exception {
    for (int i = 1; i <= 6; i++) {
      insertMatch(
          "vf-iso-" + i,
          true,
          ReplayState.IN_PROGRESS,
          "crashed-worker",
          UUID.randomUUID(),
          NOW.minusSeconds(10));
    }
    ExecutorService pool = Executors.newFixedThreadPool(2);
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<List<MatchRow>>> futures = new ArrayList<>();
      for (String owner : List.of("worker-1", "worker-2")) {
        futures.add(
            pool.submit(() -> {
              ready.countDown();
              if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("start latch timed out");
              }
              return inTx(() -> claimService.claim(owner));
            }));
      }
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      Set<String> claimedSeries = new HashSet<>();
      Set<UUID> claimedTokens = new HashSet<>();
      for (Future<List<MatchRow>> future : futures) {
        for (MatchRow row : future.get(10, TimeUnit.SECONDS)) {
          claimedSeries.add(row.seriesId());
          claimedTokens.add(Objects.requireNonNull(row.replayLeaseToken()));
        }
      }
      assertThat(claimedSeries).hasSize(6);
      assertThat(claimedTokens).hasSize(6);
    } finally {
      pool.shutdownNow();
    }

    for (int i = 1; i <= 5; i++) {
      insertMatch(
          "vf-batch-" + i,
          true,
          ReplayState.IN_PROGRESS,
          "old",
          UUID.randomUUID(),
          NOW.minusSeconds(5));
    }
    ReplayClaimService batchSizeTwo = new ReplayClaimService(readModel, feedProperties(2), clock);
    assertThat(inTx(() -> batchSizeTwo.claim("batch-worker")))
        .extracting(MatchRow::seriesId)
        .containsExactly("vf-batch-1", "vf-batch-2");
    assertThat(inTx(() -> batchSizeTwo.claim("batch-worker")))
        .extracting(MatchRow::seriesId)
        .containsExactly("vf-batch-3", "vf-batch-4");
    assertThat(inTx(() -> batchSizeTwo.claim("batch-worker")))
        .extracting(MatchRow::seriesId)
        .containsExactly("vf-batch-5");
    assertThat(inTx(() -> batchSizeTwo.claim("batch-worker"))).isEmpty();
  }

  private static MatchRow row(List<MatchRow> rows, String seriesId) {
    return rows.stream().filter(row -> row.seriesId().equals(seriesId)).findFirst().orElseThrow();
  }

  private void assertMatch(
      String seriesId,
      ReplayState expectedState,
      @Nullable String expectedOwner,
      @Nullable UUID expectedToken,
      @Nullable Instant expectedExpiresAt) {
    MatchRow row = readModel.findMatch(seriesId).orElseThrow();
    assertThat(row.replayState()).isEqualTo(expectedState);
    if (expectedOwner == null) {
      assertThat(row.replayLeaseOwner()).isNull();
    } else {
      assertThat(row.replayLeaseOwner()).isEqualTo(expectedOwner);
    }
    if (expectedToken == null) {
      assertThat(row.replayLeaseToken()).isNull();
    } else {
      assertThat(row.replayLeaseToken()).isEqualTo(expectedToken);
    }
    if (expectedExpiresAt == null) {
      assertThat(row.replayLeaseExpiresAt()).isNull();
    } else {
      assertThat(row.replayLeaseExpiresAt()).isEqualTo(expectedExpiresAt);
    }
  }
}
