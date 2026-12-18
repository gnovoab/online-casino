package com.gnovoab.casino.slot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.gnovoab.casino.slot.math.config.GameCatalog;
import com.gnovoab.casino.slot.math.config.LoadedMathPack;
import com.gnovoab.casino.slot.math.config.MathPackCatalog;
import com.gnovoab.casino.slot.round.CanonicalRequestHash;
import com.gnovoab.casino.slot.round.CreateRoundOutcome;
import com.gnovoab.casino.slot.round.RoundService;
import com.gnovoab.casino.slot.round.RoundStatus;
import com.gnovoab.casino.slot.round.persistence.ClaimedRound;
import com.gnovoab.casino.slot.round.persistence.RoundPersistence;
import com.gnovoab.casino.slot.round.saga.RngCommit;
import com.gnovoab.casino.slot.round.saga.RoundFence;
import com.gnovoab.casino.slot.round.saga.RoundSaga;
import com.gnovoab.casino.slot.round.sweeper.RoundSweeper;
import com.gnovoab.casino.slot.round.sweeper.SweeperSettings;
import com.gnovoab.casino.slot.shared.ApiErrorCode;
import com.gnovoab.casino.slot.shared.ApiException;
import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.testsupport.ControllableRng;
import com.gnovoab.casino.slot.testsupport.ControllableWalletPort;
import com.gnovoab.casino.slot.testsupport.IntegrationJwksServer;
import com.gnovoab.casino.slot.testsupport.MutableClock;
import com.gnovoab.casino.slot.testsupport.SlotApiTestConfig;
import com.gnovoab.casino.slot.walletclient.LookupOutcome;
import com.gnovoab.casino.slot.walletclient.PayoutCommand;
import com.gnovoab.casino.slot.walletclient.PayoutOutcome;
import com.gnovoab.casino.slot.walletclient.WagerAttemptGuard;
import com.gnovoab.casino.slot.walletclient.WagerCommand;
import com.gnovoab.casino.slot.walletclient.WagerLookupCommand;
import com.gnovoab.casino.slot.walletclient.WagerOutcome;
import com.gnovoab.casino.slot.walletclient.WalletPort;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest
@ActiveProfiles("dev")
@Import(SlotApiTestConfig.class)
@DisplayName(
    "Sweeper integration — leased claims, read-only reconciliation, confirmation window, escalation"
        + " (CONC-RND-4..8, AC-RND-13/15/16/17)")
class SlotSweeperIntegrationTest {

  private static final String GAME = "classic-3reel";
  private static final String COIN20 = "{\"coinValueMinorUnits\":20}";
  private static final String PERSISTED_STEPS =
      "[{\"type\":\"ROUND_COMPLETE\",\"totalWinMinorUnits\":5000}]";
  private static final Instant T0 = SlotApiTestConfig.FIXED_NOW;
  private static final Duration LEASE = Duration.ofMinutes(5);
  private static final Duration WINDOW = Duration.ofSeconds(60);
  private static final SweeperSettings DEFAULT_SETTINGS = new SweeperSettings(LEASE, WINDOW, 20, 4);

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    SlotEnginePostgres.register(registry);
    registry.add("slot.auth.jwks-url", () -> IntegrationJwksServer.get().url());
  }

  @Autowired private MutableClock clock;
  @Autowired private ControllableRng rng;
  @Autowired private ControllableWalletPort wallet;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private RoundPersistence persistence;
  @Autowired private RoundSaga saga;
  @Autowired private GameCatalog gameCatalog;
  @Autowired private MathPackCatalog mathPackCatalog;
  @Autowired private RoundService roundService;

  private SimpleMeterRegistry meterRegistry;
  private SlotMetrics metrics;
  private final List<RoundSweeper> sweepers = new ArrayList<>();

  @BeforeEach
  void setUp() {
    jdbc.update("DELETE FROM game_rounds");
    wallet.reset();
    rng.resetLosing();
    clock.set(T0);
    meterRegistry = new SimpleMeterRegistry();
    metrics = new SlotMetrics(meterRegistry);
    sweepers.clear();
  }

  @AfterEach
  void tearDown() {
    for (RoundSweeper sweeper : sweepers) {
      sweeper.shutdown();
    }
    sweepers.clear();
  }

  private RoundSweeper newSweeper(WalletPort port, SweeperSettings settings) {
    RoundSweeper sweeper =
        new RoundSweeper(
            persistence, saga, port, gameCatalog, mathPackCatalog, clock, metrics, settings);
    sweepers.add(sweeper);
    return sweeper;
  }

  private RoundSweeper newSweeper(SweeperSettings settings) {
    return newSweeper(wallet, settings);
  }

  private RoundSweeper newSweeper() {
    return newSweeper(DEFAULT_SETTINGS);
  }

  private ListAppender<ILoggingEvent> attachLogs() {
    Logger logger = (Logger) LoggerFactory.getLogger(RoundSweeper.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    return appender;
  }

  private void detachLogs(ListAppender<ILoggingEvent> appender) {
    Logger logger = (Logger) LoggerFactory.getLogger(RoundSweeper.class);
    logger.detachAppender(appender);
    appender.stop();
  }

  private static long levelCount(ListAppender<ILoggingEvent> appender, Level level) {
    return appender.list.stream().filter(event -> event.getLevel().equals(level)).count();
  }

  private double outcomeCount(String outcome) {
    var counter =
        meterRegistry.find(SlotMetrics.SWEEPER_OUTCOMES_COUNTER).tag("outcome", outcome).counter();
    return counter == null ? 0.0 : counter.count();
  }

  private UUID insertInitiated(
      UUID playerId, String key, UUID oldToken, Instant lockedUntil, Instant createdAt) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO game_rounds (id, player_id, game_id, client_idempotency_key, request_hash,
            status, coin_value_minor, total_bet_minor, locked_until, lease_owner, lease_token,
            created_at, updated_at)
        VALUES (?, ?, ?, ?, ?, 'INITIATED', 20, 100, ?, 'handler-old', ?, ?, ?)
        """,
        id,
        playerId,
        GAME,
        key,
        CanonicalRequestHash.compute(GAME, 20L, 100L),
        Timestamp.from(lockedUntil),
        oldToken,
        Timestamp.from(createdAt),
        Timestamp.from(createdAt));
    return id;
  }

  private UUID insertWagerUnknown(
      UUID playerId, String key, Instant nextRetryAt, int attemptCount, Instant createdAt) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO game_rounds (id, player_id, game_id, client_idempotency_key, request_hash,
            status, coin_value_minor, total_bet_minor, attempt_count, next_retry_at,
            created_at, updated_at)
        VALUES (?, ?, ?, ?, ?, 'WAGER_UNKNOWN', 20, 100, ?, ?, ?, ?)
        """,
        id,
        playerId,
        GAME,
        key,
        CanonicalRequestHash.compute(GAME, 20L, 100L),
        attemptCount,
        Timestamp.from(nextRetryAt),
        Timestamp.from(createdAt),
        Timestamp.from(createdAt));
    return id;
  }

  private UUID insertLeasedWagerUnknown(
      UUID playerId,
      String key,
      Instant nextRetryAt,
      Instant lockedUntil,
      String owner,
      UUID token,
      Instant createdAt) {
    UUID id = insertWagerUnknown(playerId, key, nextRetryAt, 0, createdAt);
    jdbc.update(
        "UPDATE game_rounds SET locked_until = ?, lease_owner = ?, lease_token = ? WHERE id = ?",
        Timestamp.from(lockedUntil),
        owner,
        token,
        id);
    return id;
  }

  private UUID insertPayoutPending(
      UUID playerId, String key, Instant nextRetryAt, int attemptCount, Instant createdAt) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO game_rounds (id, player_id, game_id, client_idempotency_key, request_hash,
            status, coin_value_minor, total_bet_minor, total_win_minor, math_model_id,
            math_version, math_hash, steps, balance_after_wager_minor,
            balance_after_payout_minor, attempt_count, next_retry_at, created_at, updated_at)
        VALUES (?, ?, ?, ?, ?, 'PAYOUT_PENDING', 20, 100, 5000, ?, '1.0.0', ?, CAST(? AS jsonb),
            9900, NULL, ?, ?, ?, ?)
        """,
        id,
        playerId,
        GAME,
        key,
        CanonicalRequestHash.compute(GAME, 20L, 100L),
        GAME,
        "c".repeat(64),
        PERSISTED_STEPS,
        attemptCount,
        Timestamp.from(nextRetryAt),
        Timestamp.from(createdAt),
        Timestamp.from(createdAt));
    return id;
  }

  private String status(UUID id) {
    return Objects.requireNonNull(
        jdbc.queryForObject("SELECT status FROM game_rounds WHERE id = ?", String.class, id));
  }

  private int attemptCount(UUID id) {
    Integer value =
        jdbc.queryForObject(
            "SELECT attempt_count FROM game_rounds WHERE id = ?", Integer.class, id);
    return value == null ? -1 : value;
  }

  private @Nullable Instant instant(UUID id, String column) {
    Timestamp value =
        jdbc.queryForObject(
            "SELECT " + column + " FROM game_rounds WHERE id = ?", Timestamp.class, id);
    return value == null ? null : value.toInstant();
  }

  private @Nullable String string(UUID id, String column) {
    return jdbc.queryForObject(
        "SELECT " + column + " FROM game_rounds WHERE id = ?", String.class, id);
  }

  private @Nullable Integer integer(UUID id, String column) {
    return jdbc.queryForObject(
        "SELECT " + column + " FROM game_rounds WHERE id = ?", Integer.class, id);
  }

  private @Nullable Long longValue(UUID id, String column) {
    return jdbc.queryForObject(
        "SELECT " + column + " FROM game_rounds WHERE id = ?", Long.class, id);
  }

  private void assertLeaseReleased(UUID id) {
    assertThat(instant(id, "locked_until")).isNull();
    assertThat(string(id, "lease_owner")).isNull();
    assertThat(
            jdbc.queryForObject("SELECT lease_token FROM game_rounds WHERE id = ?", UUID.class, id))
        .isNull();
  }

  private String snapshot(UUID id) {
    return Objects.requireNonNull(
        jdbc.queryForObject(
            """
            SELECT status || '|' || COALESCE(failure_code, '') || '|' ||
                COALESCE(total_win_minor::text, '') || '|' || COALESCE(steps::text, '') || '|' ||
                COALESCE(balance_after_wager_minor::text, '') || '|' ||
                COALESCE(balance_after_payout_minor::text, '') || '|' ||
                COALESCE(next_retry_at::text, '') || '|' ||
                COALESCE(locked_until::text, '') || '|' || COALESCE(lease_owner, '') || '|' ||
                COALESCE(lease_token::text, '') || '|' || attempt_count || '|' ||
                updated_at::text
            FROM game_rounds WHERE id = ?
            """,
            String.class,
            id));
  }

  private LoadedMathPack loadedPack() {
    return mathPackCatalog.find(GAME, "1.0.0").orElseThrow();
  }

  @Test
  @DisplayName(
      "TX-A claim locks both arms deterministically, mints fresh tokens, respects batch and commits"
          + " before HTTP")
  void claimDueRoundsCoversBothArmsDeterministically() {
    UUID staleToken1 = UUID.randomUUID();
    UUID staleToken2 = UUID.randomUUID();
    UUID leasedToken = UUID.randomUUID();

    UUID dueLater =
        insertWagerUnknown(UUID.randomUUID(), "claim-wu-later-01", T0.minusSeconds(10), 0, T0);
    UUID dueOldest =
        insertWagerUnknown(UUID.randomUUID(), "claim-wu-oldest-01", T0.minusSeconds(20), 0, T0);
    UUID notDue =
        insertWagerUnknown(UUID.randomUUID(), "claim-wu-future-01", T0.plusSeconds(1), 0, T0);
    UUID leased =
        insertLeasedWagerUnknown(
            UUID.randomUUID(),
            "claim-wu-leased-01",
            T0.minusSeconds(30),
            T0.plusSeconds(60),
            "other-replica",
            leasedToken,
            T0);
    UUID freshInitiated =
        insertInitiated(
            UUID.randomUUID(), "claim-init-fresh-01", UUID.randomUUID(), T0.plusSeconds(120), T0);
    UUID staleNewer =
        insertInitiated(
            UUID.randomUUID(), "claim-init-stale-newer-01", staleToken1, T0.minusSeconds(1), T0);
    UUID staleOlder =
        insertInitiated(
            UUID.randomUUID(), "claim-init-stale-older-01", staleToken2, T0.minusSeconds(10), T0);

    List<ClaimedRound> claimed = persistence.claimDueRounds(T0, LEASE, "test-owner", 2);

    assertThat(claimed)
        .extracting(ClaimedRound::roundId)
        .containsExactly(dueOldest, dueLater, staleOlder, staleNewer);
    assertThat(claimed).extracting(ClaimedRound::leaseToken).doesNotHaveDuplicates();
    assertThat(claimed)
        .allSatisfy(row -> {
          assertThat(row.leaseOwner()).isEqualTo("test-owner");
          assertThat(row.claimedAt()).isEqualTo(T0);
          assertThat(row.lockedUntil()).isEqualTo(T0.plus(LEASE));
          assertThat(row.attemptCount()).isZero();
        });
    ClaimedRound oldestClaim = claimed.get(0);
    assertThat(oldestClaim.scheduledRetryAt()).isEqualTo(T0.minusSeconds(20));
    assertThat(oldestClaim.status()).isEqualTo(RoundStatus.WAGER_UNKNOWN);
    assertThat(oldestClaim.totalBetMinorUnits()).isEqualTo(100L);
    assertThat(oldestClaim.coinValueMinorUnits()).isEqualTo(20L);
    assertThat(oldestClaim.createdAt()).isEqualTo(T0);
    ClaimedRound staleClaim = claimed.get(2);
    assertThat(staleClaim.status()).isEqualTo(RoundStatus.INITIATED);
    assertThat(staleClaim.scheduledRetryAt()).isNull();

    for (ClaimedRound row : claimed) {
      assertThat(string(row.roundId(), "lease_owner")).isEqualTo("test-owner");
      assertThat(instant(row.roundId(), "locked_until")).isEqualTo(T0.plus(LEASE));
      assertThat(
              jdbc.queryForObject(
                  "SELECT lease_token FROM game_rounds WHERE id = ?", UUID.class, row.roundId()))
          .isEqualTo(row.leaseToken());
    }
    assertThat(string(staleOlder, "lease_owner")).isEqualTo("test-owner");
    assertThat(
            jdbc.queryForObject(
                "SELECT lease_token FROM game_rounds WHERE id = ?", UUID.class, staleOlder))
        .isNotEqualTo(staleToken2);
    assertThat(string(notDue, "lease_owner")).isNull();
    assertThat(string(leased, "lease_owner")).isEqualTo("other-replica");
    assertThat(string(freshInitiated, "lease_owner")).isEqualTo("handler-old");

    assertThat(persistence.claimDueRounds(T0, LEASE, "test-owner", 2)).isEmpty();
    assertThatThrownBy(() -> persistence.claimDueRounds(T0, LEASE, "test-owner", 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("batchSize");
    assertThatThrownBy(() -> persistence.claimDueRounds(T0, LEASE, "test-owner", 101))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("batchSize");
    assertThatThrownBy(() -> persistence.claimDueRounds(T0, Duration.ZERO, "test-owner", 1))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("leaseDuration");
    assertThatThrownBy(
            () -> persistence.claimDueRounds(T0, Duration.ofSeconds(-1), "test-owner", 1))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("leaseDuration");

    Instant afterLease = T0.plus(LEASE).plusSeconds(1);
    List<ClaimedRound> reclaimed = persistence.claimDueRounds(afterLease, LEASE, "test-owner", 1);
    assertThat(reclaimed).hasSize(2);
    assertThat(reclaimed.get(0).roundId()).isEqualTo(leased);
    assertThat(reclaimed.get(0).leaseToken()).isNotEqualTo(leasedToken);
    assertThat(reclaimed.get(0).claimedAt()).isEqualTo(afterLease);
    assertThat(reclaimed.get(1).roundId()).isEqualTo(freshInitiated);
    assertThat(reclaimed.get(1).claimedAt()).isEqualTo(afterLease);
  }

  @Test
  @DisplayName(
      "Bounded worker concurrency (2) processes multiple claimed rows with genuine concurrent"
          + " wallet calls and never exceeds the configured bound")
  void multipleClaimedRowsProcessWithBoundedConcurrency() throws Exception {
    UUID first = insertWagerUnknown(UUID.randomUUID(), "parallel-01", T0, 0, T0);
    UUID second = insertWagerUnknown(UUID.randomUUID(), "parallel-02", T0, 0, T0);
    UUID third = insertWagerUnknown(UUID.randomUUID(), "parallel-03", T0, 0, T0);
    wallet.nextLookupOutcome(new LookupOutcome.Found(9_900L));
    rng.resetLosing();
    CountDownLatch concurrentEntered = new CountDownLatch(2);
    CountDownLatch release = new CountDownLatch(1);
    TrackingWalletPort tracking = new TrackingWalletPort(wallet, concurrentEntered, release);
    RoundSweeper sweeper = newSweeper(tracking, new SweeperSettings(LEASE, WINDOW, 20, 2));
    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<?> run = pool.submit(sweeper::sweepOnce);
      assertThat(concurrentEntered.await(10, TimeUnit.SECONDS)).isTrue();
      assertThat(tracking.maxInFlight()).isEqualTo(2).isLessThanOrEqualTo(2);
      release.countDown();
      run.get(10, TimeUnit.SECONDS);
    } finally {
      release.countDown();
      pool.shutdownNow();
    }

    assertThat(tracking.maxInFlight()).isEqualTo(2).isLessThanOrEqualTo(2);
    assertThat(wallet.lookupCalls()).isEqualTo(3);
    assertThat(rng.invocations()).isEqualTo(9);
    for (UUID id : List.of(first, second, third)) {
      assertThat(status(id)).isEqualTo("SETTLED");
      assertLeaseReleased(id);
    }
  }

  @Test
  @DisplayName("Bounded worker concurrency (1) serializes wallet calls within the configured bound")
  void boundedConcurrencyOfOneSerializesWalletCalls() {
    UUID first = insertWagerUnknown(UUID.randomUUID(), "serial-01", T0, 0, T0);
    UUID second = insertWagerUnknown(UUID.randomUUID(), "serial-02", T0, 0, T0);
    wallet.nextLookupOutcome(new LookupOutcome.Found(9_900L));
    rng.resetLosing();
    TrackingWalletPort tracking = new TrackingWalletPort(wallet, null, null);
    RoundSweeper sweeper = newSweeper(tracking, new SweeperSettings(LEASE, WINDOW, 20, 1));

    sweeper.sweepOnce();

    assertThat(tracking.maxInFlight()).isEqualTo(1).isLessThanOrEqualTo(1);
    assertThat(wallet.lookupCalls()).isEqualTo(2);
    assertThat(rng.invocations()).isEqualTo(6);
    assertThat(status(first)).isEqualTo("SETTLED");
    assertThat(status(second)).isEqualTo("SETTLED");
  }

  @Test
  @DisplayName(
      "CONC-RND-4: first sweeper holds the active lease in payout while a second sweep attempt"
          + " makes no claim/wallet call, then settles deterministically")
  void concurrentSweepersClaimPayoutPendingOnce() throws Exception {
    UUID player = UUID.randomUUID();
    UUID roundId = insertPayoutPending(player, "conc-payout-01", T0, 0, T0);
    wallet.nextPayoutOutcome(new PayoutOutcome.Confirmed(14_900L));
    wallet.blockPayoutsUntilReleased();
    RoundSweeper first = newSweeper();
    RoundSweeper second = newSweeper();
    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<?> firstRun = pool.submit(first::sweepOnce);
      assertThat(wallet.awaitPayoutEntered(10)).isTrue();
      assertThat(wallet.payoutCalls()).isEqualTo(1);
      UUID activeLease =
          jdbc.queryForObject(
              "SELECT lease_token FROM game_rounds WHERE id = ?", UUID.class, roundId);
      assertThat(activeLease).isNotNull();

      second.sweepOnce();

      assertThat(wallet.payoutCalls()).isEqualTo(1);
      assertThat(wallet.lookupCalls()).isZero();
      assertThat(wallet.wagerCalls()).isZero();
      assertThat(status(roundId)).isEqualTo("PAYOUT_PENDING");
      assertThat(
              jdbc.queryForObject(
                  "SELECT lease_token FROM game_rounds WHERE id = ?", UUID.class, roundId))
          .isEqualTo(activeLease);

      wallet.releasePayouts();
      firstRun.get(10, TimeUnit.SECONDS);
    } finally {
      wallet.releasePayouts();
      pool.shutdownNow();
    }

    assertThat(wallet.payoutCalls()).isEqualTo(1);
    assertThat(wallet.lookupCalls()).isZero();
    assertThat(wallet.wagerCalls()).isZero();
    assertThat(wallet.payoutCommands().get(0).idempotencyKey()).isEqualTo("payout:" + roundId);
    assertThat(status(roundId)).isEqualTo("SETTLED");
    assertThat(longValue(roundId, "balance_after_payout_minor")).isEqualTo(14_900L);
    assertThat(attemptCount(roundId)).isEqualTo(1);
    assertThat(outcomeCount("settled")).isEqualTo(1.0);
    assertLeaseReleased(roundId);
  }

  @Test
  @DisplayName(
      "CONC-RND-4: first sweeper holds the active lease in lookup while a second sweep attempt"
          + " makes no claim/wallet call, then reconciles once")
  void concurrentSweepersReconcileWagerUnknownOnce() throws Exception {
    UUID player = UUID.randomUUID();
    UUID roundId = insertWagerUnknown(player, "conc-unknown-01", T0, 0, T0);
    rng.resetLosing();
    wallet.nextLookupOutcome(new LookupOutcome.Found(9_900L));
    wallet.blockLookupsUntilReleased();
    RoundSweeper first = newSweeper();
    RoundSweeper second = newSweeper();
    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<?> firstRun = pool.submit(first::sweepOnce);
      assertThat(wallet.awaitLookupEntered(10)).isTrue();
      assertThat(wallet.lookupCalls()).isEqualTo(1);
      UUID activeLease =
          jdbc.queryForObject(
              "SELECT lease_token FROM game_rounds WHERE id = ?", UUID.class, roundId);
      assertThat(activeLease).isNotNull();

      second.sweepOnce();

      assertThat(wallet.lookupCalls()).isEqualTo(1);
      assertThat(wallet.wagerCalls()).isZero();
      assertThat(wallet.payoutCalls()).isZero();
      assertThat(status(roundId)).isEqualTo("WAGER_UNKNOWN");
      assertThat(
              jdbc.queryForObject(
                  "SELECT lease_token FROM game_rounds WHERE id = ?", UUID.class, roundId))
          .isEqualTo(activeLease);

      wallet.releaseLookups();
      firstRun.get(10, TimeUnit.SECONDS);
    } finally {
      wallet.releaseLookups();
      pool.shutdownNow();
    }

    assertThat(wallet.lookupCalls()).isEqualTo(1);
    assertThat(wallet.wagerCalls()).isZero();
    assertThat(wallet.payoutCalls()).isZero();
    assertThat(wallet.lookupCommands().get(0))
        .isEqualTo(new WagerLookupCommand(roundId, player, GAME, 100L));
    assertThat(rng.invocations()).isEqualTo(3);
    assertThat(status(roundId)).isEqualTo("SETTLED");
    assertThat(longValue(roundId, "balance_after_wager_minor")).isEqualTo(9_900L);
    assertThat(longValue(roundId, "balance_after_payout_minor")).isEqualTo(9_900L);
    assertThat(attemptCount(roundId)).isZero();
    assertLeaseReleased(roundId);
  }

  @Test
  @DisplayName(
      "Crash before WAGER: stale INITIATED lookup 404 waits confirmation window then FAILED"
          + " synthetic; no claim before due")
  void staleInitiatedLookup404ConfirmationWindowThenFailed() {
    UUID player = UUID.randomUUID();
    UUID roundId = insertInitiated(player, "crash-pre-wager-01", UUID.randomUUID(), T0, T0);
    wallet.nextLookupOutcome(LookupOutcome.NotFound.INSTANCE);
    RoundSweeper sweeper = newSweeper();

    sweeper.sweepOnce();

    assertThat(wallet.lookupCalls()).isEqualTo(1);
    assertThat(wallet.wagerCalls()).isZero();
    assertThat(rng.invocations()).isZero();
    assertThat(status(roundId)).isEqualTo("WAGER_UNKNOWN");
    assertThat(instant(roundId, "next_retry_at")).isEqualTo(T0.plus(WINDOW));
    assertThat(attemptCount(roundId)).isEqualTo(1);
    assertThat(string(roundId, "failure_code")).isNull();
    assertThat(integer(roundId, "failure_http_status")).isNull();
    assertLeaseReleased(roundId);

    clock.set(T0.plus(WINDOW).minusSeconds(1));
    sweeper.sweepOnce();
    assertThat(wallet.lookupCalls()).isEqualTo(1);
    assertThat(status(roundId)).isEqualTo("WAGER_UNKNOWN");

    clock.set(T0.plus(WINDOW));
    sweeper.sweepOnce();
    assertThat(wallet.lookupCalls()).isEqualTo(2);
    assertThat(wallet.wagerCalls()).isZero();
    assertThat(rng.invocations()).isZero();
    assertThat(status(roundId)).isEqualTo("FAILED");
    assertThat(string(roundId, "failure_code")).isEqualTo("WAGER_NOT_COMMITTED");
    assertThat(integer(roundId, "failure_http_status")).isEqualTo(503);
    assertThat(instant(roundId, "next_retry_at")).isNull();
    assertThat(attemptCount(roundId)).isEqualTo(2);
    assertLeaseReleased(roundId);
  }

  @Test
  @DisplayName(
      "T-4 interim: stale INITIATED unavailable stays unresolved WAGER_UNKNOWN with ERROR and"
          + " confirmation-floor due time, never FAILED/RNG/WAGER")
  void staleInitiatedUnavailableKeepsUnresolvedWithErrorAndFloor() {
    ListAppender<ILoggingEvent> logs = attachLogs();
    try {
      UUID player = UUID.randomUUID();
      UUID roundId = insertInitiated(player, "t4-unavailable-stale-01", UUID.randomUUID(), T0, T0);
      wallet.nextLookupOutcome(LookupOutcome.Unavailable.INSTANCE);
      RoundSweeper sweeper = newSweeper();

      sweeper.sweepOnce();

      assertThat(wallet.lookupCalls()).isEqualTo(1);
      assertThat(wallet.wagerCalls()).isZero();
      assertThat(rng.invocations()).isZero();
      assertThat(status(roundId)).isEqualTo("WAGER_UNKNOWN");
      assertThat(instant(roundId, "next_retry_at")).isEqualTo(T0.plus(WINDOW));
      assertThat(attemptCount(roundId)).isEqualTo(1);
      assertThat(string(roundId, "failure_code")).isNull();
      assertThat(levelCount(logs, Level.ERROR)).isEqualTo(1);
      assertLeaseReleased(roundId);
    } finally {
      detachLogs(logs);
    }
  }

  @Test
  @DisplayName(
      "Retryable stale-INITIATED transition preserves max(now + backoff(attempt), confirmationDue)")
  void staleInitiatedTransientPreservesConfirmationFloor() {
    UUID staleRound =
        insertInitiated(UUID.randomUUID(), "transient-stale-floor-01", UUID.randomUUID(), T0, T0);
    UUID highAttemptRound =
        insertInitiated(
            UUID.randomUUID(), "transient-stale-high-attempt-01", UUID.randomUUID(), T0, T0);
    jdbc.update("UPDATE game_rounds SET attempt_count = 3 WHERE id = ?", highAttemptRound);
    wallet.nextLookupOutcome(LookupOutcome.TransientFailure.INSTANCE);
    RoundSweeper sweeper = newSweeper();

    sweeper.sweepOnce();

    assertThat(wallet.lookupCalls()).isEqualTo(2);
    assertThat(wallet.wagerCalls()).isZero();
    assertThat(rng.invocations()).isZero();
    assertThat(status(staleRound)).isEqualTo("WAGER_UNKNOWN");
    assertThat(instant(staleRound, "next_retry_at")).isEqualTo(T0.plus(WINDOW));
    assertThat(instant(highAttemptRound, "next_retry_at")).isEqualTo(T0.plus(RoundSaga.backoff(3)));
    assertThat(attemptCount(staleRound)).isEqualTo(1);
    assertThat(attemptCount(highAttemptRound)).isEqualTo(4);
    assertThat(string(staleRound, "failure_code")).isNull();
    assertThat(string(highAttemptRound, "failure_code")).isNull();
    assertLeaseReleased(staleRound);
    assertLeaseReleased(highAttemptRound);
  }

  @Test
  @DisplayName(
      "T-4 interim: WAGER_UNKNOWN unavailable stays unresolved with backoff and ERROR, no"
          + " FAILED/RNG/WAGER")
  void wagerUnknownUnavailableKeepsUnresolvedWithBackoff() {
    ListAppender<ILoggingEvent> logs = attachLogs();
    try {
      UUID player = UUID.randomUUID();
      UUID roundId = insertWagerUnknown(player, "t4-unavailable-unknown-01", T0, 1, T0);
      wallet.nextLookupOutcome(LookupOutcome.Unavailable.INSTANCE);
      RoundSweeper sweeper = newSweeper();

      sweeper.sweepOnce();

      assertThat(wallet.lookupCalls()).isEqualTo(1);
      assertThat(wallet.wagerCalls()).isZero();
      assertThat(rng.invocations()).isZero();
      assertThat(status(roundId)).isEqualTo("WAGER_UNKNOWN");
      assertThat(instant(roundId, "next_retry_at")).isEqualTo(T0.plus(RoundSaga.backoff(1)));
      assertThat(attemptCount(roundId)).isEqualTo(2);
      assertThat(string(roundId, "failure_code")).isNull();
      assertThat(levelCount(logs, Level.ERROR)).isEqualTo(1);
      assertLeaseReleased(roundId);
    } finally {
      detachLogs(logs);
    }
  }

  @Test
  @DisplayName(
      "Crash after WAGER committed: stale INITIATED lookup 200 settles via single-commit RNG once"
          + " and never re-POSTs WAGER")
  void staleInitiatedLookupFoundSettlesOnceWithoutWagerRepost() {
    UUID player = UUID.randomUUID();
    UUID roundId = insertInitiated(player, "crash-post-wager-01", UUID.randomUUID(), T0, T0);
    wallet.nextLookupOutcome(new LookupOutcome.Found(9_900L));
    wallet.nextPayoutOutcome(new PayoutOutcome.Confirmed(14_900L));
    rng.resetWinningBellTripleCoin20();
    RoundSweeper sweeper = newSweeper();

    sweeper.sweepOnce();

    assertThat(wallet.lookupCalls()).isEqualTo(1);
    assertThat(wallet.wagerCalls()).isZero();
    assertThat(wallet.payoutCalls()).isEqualTo(1);
    assertThat(wallet.payoutCommands().get(0).amountMinorUnits()).isEqualTo(5_000L);
    assertThat(wallet.payoutCommands().get(0).idempotencyKey()).isEqualTo("payout:" + roundId);
    assertThat(rng.invocations()).isEqualTo(3);
    assertThat(status(roundId)).isEqualTo("SETTLED");
    assertThat(longValue(roundId, "total_win_minor")).isEqualTo(5_000L);
    assertThat(longValue(roundId, "balance_after_wager_minor")).isEqualTo(9_900L);
    assertThat(longValue(roundId, "balance_after_payout_minor")).isEqualTo(14_900L);
    assertThat(string(roundId, "steps")).contains("totalWinMinorUnits");
    assertThat(string(roundId, "math_model_id")).isEqualTo(GAME);
    assertThat(instant(roundId, "settled_at")).isNotNull();
    assertThat(instant(roundId, "next_retry_at")).isNull();
    assertThat(attemptCount(roundId)).isEqualTo(1);
    assertLeaseReleased(roundId);

    sweeper.sweepOnce();
    assertThat(rng.invocations()).isEqualTo(3);
    assertThat(wallet.payoutCalls()).isEqualTo(1);
    assertThat(wallet.lookupCalls()).isEqualTo(1);
    assertThat(wallet.wagerCalls()).isZero();
  }

  @Test
  @DisplayName("Stale INITIATED lookup 200 zero win settles SETTLED and skips payout")
  void staleInitiatedLookupFoundZeroWinSkipsPayout() {
    UUID player = UUID.randomUUID();
    UUID roundId = insertInitiated(player, "crash-post-wager-lose-01", UUID.randomUUID(), T0, T0);
    wallet.nextLookupOutcome(new LookupOutcome.Found(9_900L));
    rng.resetLosing();
    RoundSweeper sweeper = newSweeper();

    sweeper.sweepOnce();

    assertThat(wallet.lookupCalls()).isEqualTo(1);
    assertThat(wallet.wagerCalls()).isZero();
    assertThat(wallet.payoutCalls()).isZero();
    assertThat(rng.invocations()).isEqualTo(3);
    assertThat(status(roundId)).isEqualTo("SETTLED");
    assertThat(longValue(roundId, "total_win_minor")).isZero();
    assertThat(longValue(roundId, "balance_after_payout_minor")).isEqualTo(9_900L);
    assertThat(instant(roundId, "settled_at")).isNotNull();
    assertThat(attemptCount(roundId)).isZero();
    assertLeaseReleased(roundId);
  }

  @Test
  @DisplayName(
      "CONC-RND-5 lookup 200 on WAGER_UNKNOWN settles via single-commit RNG with no WAGER re-POST")
  void wagerUnknownLookupFoundSettlesZeroWin() {
    UUID player = UUID.randomUUID();
    UUID roundId = insertWagerUnknown(player, "conc-lookup-found-01", T0, 0, T0);
    wallet.nextLookupOutcome(new LookupOutcome.Found(9_900L));
    rng.resetLosing();
    RoundSweeper sweeper = newSweeper();

    sweeper.sweepOnce();

    assertThat(wallet.lookupCalls()).isEqualTo(1);
    assertThat(wallet.wagerCalls()).isZero();
    assertThat(wallet.payoutCalls()).isZero();
    assertThat(rng.invocations()).isEqualTo(3);
    assertThat(status(roundId)).isEqualTo("SETTLED");
    assertThat(longValue(roundId, "balance_after_wager_minor")).isEqualTo(9_900L);
    assertThat(longValue(roundId, "balance_after_payout_minor")).isEqualTo(9_900L);
    assertThat(attemptCount(roundId)).isZero();
    assertLeaseReleased(roundId);
  }

  @Test
  @DisplayName(
      "CONC-RND-5: WAGER_UNKNOWN lookup 404 at due transitions to guarded FAILED synthetic and"
          + " same-key replay returns fixed 503 without re-debit")
  void wagerUnknownLookupNotFoundFailsWithSyntheticReplay() {
    UUID player = UUID.randomUUID();
    String key = "sync-ambiguous-unknown-01";
    wallet.nextWagerOutcome(WagerOutcome.Ambiguous.INSTANCE);
    CreateRoundOutcome created = roundService.createRound(player, GAME, key, COIN20);
    assertThat(created.httpStatus()).isEqualTo(202);
    assertThat(created.round().status()).isEqualTo(RoundStatus.WAGER_UNKNOWN);
    UUID roundId = created.round().roundId();
    assertThat(wallet.wagerCalls()).isEqualTo(1);
    assertThat(instant(roundId, "next_retry_at")).isEqualTo(T0.plusSeconds(30));

    wallet.reset();
    wallet.nextLookupOutcome(LookupOutcome.NotFound.INSTANCE);
    rng.resetLosing();
    RoundSweeper sweeper = newSweeper();

    sweeper.sweepOnce();
    assertThat(wallet.lookupCalls()).isZero();
    assertThat(status(roundId)).isEqualTo("WAGER_UNKNOWN");

    clock.set(T0.plusSeconds(30));
    sweeper.sweepOnce();

    assertThat(wallet.lookupCalls()).isEqualTo(1);
    assertThat(wallet.wagerCalls()).isZero();
    assertThat(rng.invocations()).isZero();
    assertThat(status(roundId)).isEqualTo("FAILED");
    assertThat(string(roundId, "failure_code")).isEqualTo("WAGER_NOT_COMMITTED");
    assertThat(integer(roundId, "failure_http_status")).isEqualTo(503);
    assertThat(instant(roundId, "next_retry_at")).isNull();
    assertThat(attemptCount(roundId)).isEqualTo(2);
    assertLeaseReleased(roundId);

    assertThatThrownBy(() -> roundService.createRound(player, GAME, key, COIN20))
        .isInstanceOf(ApiException.class)
        .satisfies(ex ->
            assertThat(((ApiException) ex).errorCode())
                .isEqualTo(ApiErrorCode.WAGER_NOT_COMMITTED));
    assertThat(wallet.wagerCalls()).isZero();
    assertThat(wallet.lookupCalls()).isEqualTo(1);
    assertThat(rng.invocations()).isZero();
  }

  @Test
  @DisplayName("WAGER_UNKNOWN backoff schedule follows 30s, 1m, 2m, 5m, 15m cap with attempt_count")
  void wagerUnknownBackoffSchedule() {
    UUID player = UUID.randomUUID();
    UUID roundId = insertWagerUnknown(player, "backoff-schedule-01", T0, 0, T0);
    wallet.nextLookupOutcome(LookupOutcome.TransientFailure.INSTANCE);
    RoundSweeper sweeper = newSweeper();
    long[] expectedBackoffs = {30L, 60L, 120L, 300L, 900L, 900L};

    Instant now = T0;
    for (int i = 0; i < expectedBackoffs.length; i++) {
      clock.set(now);
      sweeper.sweepOnce();
      now = now.plusSeconds(expectedBackoffs[i]);
      assertThat(status(roundId)).isEqualTo("WAGER_UNKNOWN");
      assertThat(instant(roundId, "next_retry_at")).isEqualTo(now);
      assertThat(attemptCount(roundId)).isEqualTo(i + 1);
      assertLeaseReleased(roundId);
    }
    assertThat(wallet.lookupCalls()).isEqualTo(expectedBackoffs.length);
    assertThat(wallet.wagerCalls()).isZero();
    assertThat(rng.invocations()).isZero();
  }

  @Test
  @DisplayName("Lookup mismatch halts to RECONCILIATION_REQUIRED with ERROR and never invokes RNG")
  void lookupMismatchNoRng() {
    ListAppender<ILoggingEvent> logs = attachLogs();
    try {
      UUID unknown = insertWagerUnknown(UUID.randomUUID(), "mismatch-unknown-01", T0, 0, T0);
      UUID stale =
          insertInitiated(UUID.randomUUID(), "mismatch-stale-01", UUID.randomUUID(), T0, T0);
      wallet.nextLookupOutcome(LookupOutcome.Mismatch.INSTANCE);
      RoundSweeper sweeper = newSweeper();

      sweeper.sweepOnce();

      assertThat(wallet.lookupCalls()).isEqualTo(2);
      assertThat(wallet.wagerCalls()).isZero();
      assertThat(wallet.payoutCalls()).isZero();
      assertThat(rng.invocations()).isZero();
      for (UUID id : List.of(unknown, stale)) {
        assertThat(status(id)).isEqualTo("RECONCILIATION_REQUIRED");
        assertThat(instant(id, "next_retry_at")).isNull();
        assertThat(attemptCount(id)).isEqualTo(1);
        assertLeaseReleased(id);
      }
      assertThat(levelCount(logs, Level.ERROR)).isEqualTo(2);
      assertThat(meterRegistry.get(SlotMetrics.SWEEPER_RECONCILIATION_COUNTER).counter().count())
          .isEqualTo(2.0);
      assertThat(outcomeCount("reconciliation_required")).isEqualTo(2.0);
      assertThat(logs.list)
          .allSatisfy(event -> assertThat(event.getFormattedMessage()).doesNotContain("playerId="));
    } finally {
      detachLogs(logs);
    }
  }

  @Test
  @DisplayName(
      "CONC-RND-7/AC-RND-15: PAYOUT_PENDING re-POSTs the same key, backs off transiently, then"
          + " settles")
  void payoutPendingRetrySameKeyBackoffThenSettle() {
    UUID player = UUID.randomUUID();
    UUID roundId = insertPayoutPending(player, "payout-retry-01", T0, 0, T0);
    wallet.nextPayoutOutcome(PayoutOutcome.TransientFailure.INSTANCE);
    RoundSweeper sweeper = newSweeper();

    sweeper.sweepOnce();

    assertThat(wallet.payoutCalls()).isEqualTo(1);
    assertThat(wallet.lookupCalls()).isZero();
    assertThat(wallet.payoutCommands().get(0).idempotencyKey()).isEqualTo("payout:" + roundId);
    assertThat(wallet.payoutCommands().get(0).amountMinorUnits()).isEqualTo(5_000L);
    assertThat(status(roundId)).isEqualTo("PAYOUT_PENDING");
    assertThat(longValue(roundId, "balance_after_payout_minor")).isNull();
    assertThat(instant(roundId, "next_retry_at")).isEqualTo(T0.plusSeconds(30));
    assertThat(attemptCount(roundId)).isEqualTo(1);
    assertLeaseReleased(roundId);

    clock.set(T0.plusSeconds(29));
    sweeper.sweepOnce();
    assertThat(wallet.payoutCalls()).isEqualTo(1);
    assertThat(status(roundId)).isEqualTo("PAYOUT_PENDING");

    clock.set(T0.plusSeconds(30));
    wallet.nextPayoutOutcome(new PayoutOutcome.Confirmed(14_900L));
    sweeper.sweepOnce();

    assertThat(wallet.payoutCalls()).isEqualTo(2);
    assertThat(wallet.payoutCommands().get(1).idempotencyKey()).isEqualTo("payout:" + roundId);
    assertThat(status(roundId)).isEqualTo("SETTLED");
    assertThat(longValue(roundId, "balance_after_payout_minor")).isEqualTo(14_900L);
    assertThat(instant(roundId, "settled_at")).isEqualTo(T0.plusSeconds(30));
    assertThat(instant(roundId, "next_retry_at")).isNull();
    assertThat(attemptCount(roundId)).isEqualTo(2);
    assertThat(rng.invocations()).isZero();
    assertLeaseReleased(roundId);

    sweeper.sweepOnce();
    assertThat(wallet.payoutCalls()).isEqualTo(2);
  }

  @Test
  @DisplayName(
      "AC-RND-16: PAYOUT non-retryable (422 PAYOUT_WINDOW_EXPIRED) halts to"
          + " RECONCILIATION_REQUIRED with ERROR")
  void payoutPendingNonRetryableHaltsWithError() {
    ListAppender<ILoggingEvent> logs = attachLogs();
    try {
      UUID player = UUID.randomUUID();
      UUID roundId = insertPayoutPending(player, "payout-window-expired-01", T0, 0, T0);
      wallet.nextPayoutOutcome(PayoutOutcome.NonRetryable.INSTANCE);
      RoundSweeper sweeper = newSweeper();

      sweeper.sweepOnce();

      assertThat(wallet.payoutCalls()).isEqualTo(1);
      assertThat(wallet.lookupCalls()).isZero();
      assertThat(status(roundId)).isEqualTo("RECONCILIATION_REQUIRED");
      assertThat(longValue(roundId, "balance_after_payout_minor")).isNull();
      assertThat(instant(roundId, "next_retry_at")).isNull();
      assertThat(attemptCount(roundId)).isEqualTo(1);
      assertThat(levelCount(logs, Level.ERROR)).isEqualTo(1);
      assertThat(meterRegistry.get(SlotMetrics.SWEEPER_RECONCILIATION_COUNTER).counter().count())
          .isEqualTo(1.0);
      assertLeaseReleased(roundId);
    } finally {
      detachLogs(logs);
    }
  }

  @Test
  @DisplayName(
      "CONC-RND-8/AC-RND-17: 1h WARN boundary is strict and retries continue; 20h halt covers all"
          + " unresolved statuses before HTTP and unblocks a new spin")
  void escalationBoundariesWarnThenHaltAndUnblock() {
    ListAppender<ILoggingEvent> logs = attachLogs();
    try {
      UUID warnPlayer = UUID.randomUUID();
      UUID warnRound =
          insertPayoutPending(
              warnPlayer, "stuck-boundary-01", T0, 0, T0.minus(Duration.ofHours(1)));
      wallet.nextPayoutOutcome(PayoutOutcome.TransientFailure.INSTANCE);
      RoundSweeper sweeper = newSweeper();

      sweeper.sweepOnce();

      assertThat(status(warnRound)).isEqualTo("PAYOUT_PENDING");
      assertThat(levelCount(logs, Level.WARN)).isZero();
      assertThat(meterRegistry.find(SlotMetrics.SWEEPER_STUCK_COUNTER).counter()).isNull();
      assertThat(attemptCount(warnRound)).isEqualTo(1);

      clock.set(T0.plusSeconds(30));
      sweeper.sweepOnce();

      assertThat(status(warnRound)).isEqualTo("PAYOUT_PENDING");
      assertThat(wallet.payoutCalls()).isEqualTo(2);
      assertThat(levelCount(logs, Level.WARN)).isEqualTo(1);
      assertThat(meterRegistry.get(SlotMetrics.SWEEPER_STUCK_COUNTER).counter().count())
          .isEqualTo(1.0);
      assertThat(attemptCount(warnRound)).isEqualTo(2);
      assertThat(instant(warnRound, "next_retry_at")).isEqualTo(T0.plusSeconds(90));

      jdbc.update("DELETE FROM game_rounds");
      clock.set(T0);
      logs.list.clear();
      wallet.reset();

      UUID haltPlayer = UUID.randomUUID();
      UUID payoutHalt =
          insertPayoutPending(haltPlayer, "halt-payout-01", T0, 0, T0.minus(Duration.ofHours(20)));
      UUID unknownHalt =
          insertWagerUnknown(
              UUID.randomUUID(), "halt-unknown-01", T0, 0, T0.minus(Duration.ofHours(20)));
      UUID initiatedHalt =
          insertInitiated(
              UUID.randomUUID(),
              "halt-initiated-01",
              UUID.randomUUID(),
              T0,
              T0.minus(Duration.ofHours(20)));
      UUID justBeforeHaltPlayer = UUID.randomUUID();
      UUID justBeforeHalt =
          insertPayoutPending(
              justBeforeHaltPlayer,
              "halt-boundary-before-01",
              T0,
              0,
              T0.minus(Duration.ofHours(20)).plusSeconds(1));
      wallet.nextPayoutOutcome(new PayoutOutcome.Confirmed(14_900L));
      RoundSweeper haltingSweeper = newSweeper(new SweeperSettings(LEASE, WINDOW, 20, 1));

      haltingSweeper.sweepOnce();

      for (UUID id : List.of(payoutHalt, unknownHalt, initiatedHalt)) {
        assertThat(status(id)).isEqualTo("RECONCILIATION_REQUIRED");
        assertThat(instant(id, "next_retry_at")).isNull();
        assertThat(attemptCount(id)).isEqualTo(1);
        assertLeaseReleased(id);
      }
      assertThat(status(justBeforeHalt)).isEqualTo("SETTLED");
      assertThat(wallet.lookupCalls()).isZero();
      assertThat(wallet.wagerCalls()).isZero();
      assertThat(wallet.payoutCalls()).isEqualTo(1);
      assertThat(levelCount(logs, Level.ERROR)).isEqualTo(3);
      assertThat(meterRegistry.get(SlotMetrics.SWEEPER_RECONCILIATION_COUNTER).counter().count())
          .isEqualTo(3.0);

      rng.resetLosing();
      CreateRoundOutcome fresh =
          roundService.createRound(haltPlayer, GAME, "fresh-spin-after-halt-01", COIN20);
      assertThat(fresh.httpStatus()).isEqualTo(200);
      assertThat(fresh.round().status()).isEqualTo(RoundStatus.SETTLED);
      assertThat(wallet.wagerCalls()).isEqualTo(1);
      assertThat(status(payoutHalt)).isEqualTo("RECONCILIATION_REQUIRED");
    } finally {
      detachLogs(logs);
    }
  }

  @Test
  @DisplayName(
      "Same-replica re-claim mints a fresh token (CR-2) and the stale worker finish is a no-op"
          + " (CONC-RND-6)")
  void sameReplicaReclaimFencesStaleWorker() {
    UUID player = UUID.randomUUID();
    UUID roundId = insertWagerUnknown(player, "reclaim-01", T0, 0, T0);
    List<ClaimedRound> firstClaim = persistence.claimDueRounds(T0, LEASE, "same-replica", 10);
    assertThat(firstClaim).hasSize(1);
    UUID tokenA = firstClaim.get(0).leaseToken();

    Instant reClaimTime = T0.plus(LEASE).plusSeconds(1);
    clock.set(reClaimTime);
    List<ClaimedRound> secondClaim =
        persistence.claimDueRounds(reClaimTime, LEASE, "same-replica", 10);
    assertThat(secondClaim).hasSize(1);
    UUID tokenB = secondClaim.get(0).leaseToken();
    assertThat(tokenB).isNotEqualTo(tokenA);
    assertThat(secondClaim.get(0).leaseOwner()).isEqualTo("same-replica");
    String snapshotBeforeStale = snapshot(roundId);

    rng.resetWinningBellTripleCoin20();
    Instant leaseUntil = reClaimTime.plus(LEASE);
    RngCommit stale =
        saga.settleConfirmedWager(
            new RoundFence(roundId, RoundStatus.WAGER_UNKNOWN, tokenA),
            loadedPack(),
            20L,
            9_900L,
            "same-replica",
            leaseUntil,
            leaseUntil);
    assertThat(stale.applied()).isFalse();
    assertThat(stale.totalWinMinorUnits()).isZero();
    assertThat(rng.invocations()).isEqualTo(3);
    assertThat(snapshot(roundId)).isEqualTo(snapshotBeforeStale);
    assertThat(status(roundId)).isEqualTo("WAGER_UNKNOWN");
    assertThat(
            jdbc.queryForObject(
                "SELECT lease_token FROM game_rounds WHERE id = ?", UUID.class, roundId))
        .isEqualTo(tokenB);

    rng.resetWinningBellTripleCoin20();
    RngCommit current =
        saga.settleConfirmedWager(
            new RoundFence(roundId, RoundStatus.WAGER_UNKNOWN, tokenB),
            loadedPack(),
            20L,
            9_900L,
            "same-replica",
            leaseUntil,
            leaseUntil);
    assertThat(current.applied()).isTrue();
    assertThat(current.totalWinMinorUnits()).isEqualTo(5_000L);
    assertThat(status(roundId)).isEqualTo("PAYOUT_PENDING");
    assertThat(
            jdbc.queryForObject(
                "SELECT lease_token FROM game_rounds WHERE id = ?", UUID.class, roundId))
        .isEqualTo(tokenB);
  }

  @Test
  @DisplayName(
      "Sync-vs-sweeper race: sweeper skips a live sync creator lease; after lease expiry a stale"
          + " sync finish affects 0 rows and never regresses SETTLED")
  void syncVsSweeperRaceOnPayoutPendingLease() {
    UUID player = UUID.randomUUID();
    UUID roundId = insertPayoutPending(player, "sync-vs-sweeper-01", T0, 0, T0);
    UUID syncToken = UUID.randomUUID();
    Instant syncLeaseUntil = T0.plusSeconds(60);
    jdbc.update(
        "UPDATE game_rounds SET locked_until = ?, lease_owner = 'request-sync', lease_token = ?"
            + " WHERE id = ?",
        Timestamp.from(syncLeaseUntil),
        syncToken,
        roundId);
    wallet.nextPayoutOutcome(new PayoutOutcome.Confirmed(14_900L));
    RoundSweeper sweeper = newSweeper();

    sweeper.sweepOnce();
    assertThat(wallet.payoutCalls()).isZero();
    assertThat(status(roundId)).isEqualTo("PAYOUT_PENDING");
    assertThat(
            jdbc.queryForObject(
                "SELECT lease_token FROM game_rounds WHERE id = ?", UUID.class, roundId))
        .isEqualTo(syncToken);

    clock.set(syncLeaseUntil.plusSeconds(1));
    sweeper.sweepOnce();

    assertThat(wallet.payoutCalls()).isEqualTo(1);
    assertThat(status(roundId)).isEqualTo("SETTLED");
    assertThat(longValue(roundId, "balance_after_payout_minor")).isEqualTo(14_900L);
    assertThat(attemptCount(roundId)).isEqualTo(1);

    var staleSettle =
        saga.settlePayout(new RoundFence(roundId, RoundStatus.PAYOUT_PENDING, syncToken), 9_999L);
    assertThat(staleSettle.applied()).isFalse();
    assertThat(staleSettle.round().status()).isEqualTo(RoundStatus.SETTLED);
    assertThat(staleSettle.round().balanceAfterPayoutMinorUnits()).isEqualTo(14_900L);

    var staleRelease =
        saga.releasePayoutTransient(
            new RoundFence(roundId, RoundStatus.PAYOUT_PENDING, syncToken),
            syncLeaseUntil.plusSeconds(30));
    assertThat(staleRelease.applied()).isFalse();
    assertThat(staleRelease.round().status()).isEqualTo(RoundStatus.SETTLED);
    assertThat(status(roundId)).isEqualTo("SETTLED");
    assertThat(longValue(roundId, "balance_after_payout_minor")).isEqualTo(14_900L);
    assertThat(attemptCount(roundId)).isEqualTo(1);
    assertLeaseReleased(roundId);
  }

  @Test
  @DisplayName(
      "Stale INITIATED Unavailable moves to WAGER_UNKNOWN with confirmation floor and the 20h"
          + " halt resolves it to RECONCILIATION_REQUIRED with ERROR before HTTP")
  void staleInitiatedUnavailableThenHaltAt20hResolves() {
    ListAppender<ILoggingEvent> logs = attachLogs();
    try {
      UUID player = UUID.randomUUID();
      UUID roundId = insertInitiated(player, "t4-halt-01", UUID.randomUUID(), T0, T0);
      wallet.nextLookupOutcome(LookupOutcome.Unavailable.INSTANCE);
      RoundSweeper sweeper = newSweeper();

      sweeper.sweepOnce();
      assertThat(status(roundId)).isEqualTo("WAGER_UNKNOWN");
      assertThat(instant(roundId, "next_retry_at")).isEqualTo(T0.plus(WINDOW));

      clock.set(T0.plus(Duration.ofHours(20)));
      wallet.nextLookupOutcome(LookupOutcome.Unavailable.INSTANCE);
      sweeper.sweepOnce();

      assertThat(wallet.lookupCalls()).isEqualTo(1);
      assertThat(status(roundId)).isEqualTo("RECONCILIATION_REQUIRED");
      assertThat(attemptCount(roundId)).isEqualTo(2);
      assertThat(levelCount(logs, Level.ERROR)).isEqualTo(2);
      assertLeaseReleased(roundId);
    } finally {
      detachLogs(logs);
    }
  }

  @Test
  @DisplayName(
      "Stale-handler resume: handler paused before WAGER after grace expiry loses its lease to"
          + " the sweeper, sends no WAGER/debit and returns the persisted state")
  void staleHandlerResumeIsFencedBeforeWagerSend() throws Exception {
    UUID player = UUID.randomUUID();
    String key = "stale-handler-resume-01";
    wallet.blockWagersBeforeGuardUntilReleased();
    wallet.nextLookupOutcome(LookupOutcome.NotFound.INSTANCE);
    rng.resetLosing();
    RoundSweeper sweeper = newSweeper();
    ExecutorService pool = Executors.newSingleThreadExecutor();
    try {
      Future<CreateRoundOutcome> handler =
          pool.submit(() -> roundService.createRound(player, GAME, key, COIN20));
      assertThat(wallet.awaitWagerPreGuardEntered(10)).isTrue();
      UUID roundId =
          Objects.requireNonNull(
              jdbc.queryForObject(
                  "SELECT id FROM game_rounds WHERE player_id = ? AND client_idempotency_key = ?",
                  UUID.class,
                  player,
                  key));
      assertThat(status(roundId)).isEqualTo("INITIATED");
      Instant advanceBeyondGrace = T0.plusSeconds(121);
      clock.set(advanceBeyondGrace);

      sweeper.sweepOnce();

      assertThat(wallet.lookupCalls()).isEqualTo(1);
      assertThat(wallet.wagerCalls()).isZero();
      assertThat(wallet.wagerCommands()).isEmpty();
      assertThat(rng.invocations()).isZero();
      assertThat(status(roundId)).isEqualTo("WAGER_UNKNOWN");
      assertThat(instant(roundId, "next_retry_at")).isEqualTo(advanceBeyondGrace.plus(WINDOW));
      assertLeaseReleased(roundId);

      wallet.releaseWagersBeforeGuard();
      CreateRoundOutcome resumed = handler.get(10, TimeUnit.SECONDS);

      assertThat(resumed.httpStatus()).isEqualTo(202);
      assertThat(resumed.round().roundId()).isEqualTo(roundId);
      assertThat(resumed.round().status()).isEqualTo(RoundStatus.WAGER_UNKNOWN);
      assertThat(resumed.retryAfterSeconds()).isEqualTo(2);
      assertThat(wallet.wagerCalls()).isZero();
      assertThat(wallet.wagerCommands()).isEmpty();
      assertThat(wallet.lookupCalls()).isEqualTo(1);
      assertThat(rng.invocations()).isZero();
      assertThat(status(roundId)).isEqualTo("WAGER_UNKNOWN");
    } finally {
      wallet.releaseWagersBeforeGuard();
      pool.shutdownNow();
    }
  }

  private static final class TrackingWalletPort implements WalletPort {
    private final WalletPort delegate;
    private final @Nullable CountDownLatch concurrentEntered;
    private final @Nullable CountDownLatch release;
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicInteger maxInFlight = new AtomicInteger();

    TrackingWalletPort(
        WalletPort delegate,
        @Nullable CountDownLatch concurrentEntered,
        @Nullable CountDownLatch release) {
      this.delegate = delegate;
      this.concurrentEntered = concurrentEntered;
      this.release = release;
    }

    int maxInFlight() {
      return maxInFlight.get();
    }

    @Override
    public WagerOutcome wager(WagerCommand command, WagerAttemptGuard beforeAttempt) {
      return delegate.wager(command, beforeAttempt);
    }

    @Override
    public PayoutOutcome payout(PayoutCommand command) {
      return delegate.payout(command);
    }

    @Override
    public LookupOutcome lookupWager(WagerLookupCommand command) {
      int active = inFlight.incrementAndGet();
      maxInFlight.accumulateAndGet(active, Math::max);
      try {
        if (concurrentEntered != null && release != null) {
          concurrentEntered.countDown();
          try {
            if (!release.await(20, TimeUnit.SECONDS)) {
              throw new IllegalStateException("Timed out waiting to release tracked lookup");
            }
          } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while tracking lookup", ex);
          }
        }
        return delegate.lookupWager(command);
      } finally {
        inFlight.decrementAndGet();
      }
    }
  }
}
