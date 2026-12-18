package com.gnovoab.casino.slot.round.sweeper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.slot.math.config.GameCatalog;
import com.gnovoab.casino.slot.math.config.MathPackCatalog;
import com.gnovoab.casino.slot.round.GameRound;
import com.gnovoab.casino.slot.round.RoundStatus;
import com.gnovoab.casino.slot.round.persistence.ClaimedRound;
import com.gnovoab.casino.slot.round.persistence.RoundPersistence;
import com.gnovoab.casino.slot.round.saga.GuardedTransition;
import com.gnovoab.casino.slot.round.saga.RngCommit;
import com.gnovoab.casino.slot.round.saga.RoundFence;
import com.gnovoab.casino.slot.round.saga.RoundSaga;
import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.testsupport.MutableClock;
import com.gnovoab.casino.slot.testsupport.TestMathCatalog;
import com.gnovoab.casino.slot.walletclient.LookupOutcome;
import com.gnovoab.casino.slot.walletclient.PayoutOutcome;
import com.gnovoab.casino.slot.walletclient.WalletPort;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("RoundSweeper — defensive branches, lease-lost handling and persisted due floors")
class RoundSweeperTest {

  private static final Instant T0 = Instant.parse("2026-12-17T12:00:00Z");
  private static final String GAME = "classic-3reel";
  private static final String HASH = "a".repeat(64);

  private MutableClock clock;
  private RoundPersistence persistence;
  private RoundSaga saga;
  private WalletPort walletPort;
  private SimpleMeterRegistry registry;
  private RoundSweeper sweeper;
  private UUID roundId;
  private UUID playerId;
  private UUID token;
  private final GameCatalog gameCatalog = TestMathCatalog.catalog().games();
  private final MathPackCatalog mathPackCatalog = TestMathCatalog.catalog().packs();

  @BeforeEach
  void setUp() {
    clock = new MutableClock(T0);
    persistence = mock(RoundPersistence.class);
    saga = mock(RoundSaga.class);
    walletPort = mock(WalletPort.class);
    registry = new SimpleMeterRegistry();
    sweeper =
        new RoundSweeper(
            persistence,
            saga,
            walletPort,
            gameCatalog,
            mathPackCatalog,
            clock,
            new SlotMetrics(registry),
            SweeperSettings.defaults());
    roundId = UUID.randomUUID();
    playerId = UUID.randomUUID();
    token = UUID.randomUUID();
  }

  @AfterEach
  void tearDown() {
    sweeper.shutdown();
  }

  private ClaimedRound claim(
      RoundStatus status,
      @Nullable Long totalWin,
      @Nullable Instant scheduledRetryAt,
      int attemptCount) {
    return new ClaimedRound(
        roundId,
        playerId,
        GAME,
        status,
        20L,
        100L,
        totalWin,
        attemptCount,
        scheduledRetryAt,
        T0,
        T0,
        T0.plus(Duration.ofMinutes(5)),
        "replica-1",
        token);
  }

  private GameRound roundSnapshot() {
    return new GameRound(
        roundId,
        playerId,
        GAME,
        "idem-key-0001",
        HASH,
        RoundStatus.WAGER_UNKNOWN,
        20L,
        100L,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        0,
        T0,
        null,
        null,
        null,
        T0,
        T0,
        null);
  }

  private GuardedTransition guarded(boolean applied) {
    return new GuardedTransition(applied, roundSnapshot());
  }

  private double outcomeCount(String outcome) {
    var counter =
        registry.find(SlotMetrics.SWEEPER_OUTCOMES_COUNTER).tag("outcome", outcome).counter();
    return counter == null ? 0.0 : counter.count();
  }

  private void stubClaim(ClaimedRound claimed) {
    when(persistence.claimDueRounds(any(), any(), anyString(), anyInt()))
        .thenReturn(List.of(claimed));
  }

  @Test
  @DisplayName("ClaimedRound.toString redacts playerId and leaseToken")
  void claimedRoundToStringRedactsPlayerAndToken() {
    ClaimedRound value = claim(RoundStatus.WAGER_UNKNOWN, null, T0, 0);

    assertThat(value.toString())
        .contains("playerId=<redacted>")
        .contains("leaseToken=<redacted>")
        .doesNotContain(playerId.toString())
        .doesNotContain(token.toString());
  }

  @Test
  @DisplayName("Claim failure is logged and swallowed without processing rows")
  void claimFailureIsSwallowed() {
    when(persistence.claimDueRounds(any(), any(), anyString(), anyInt()))
        .thenThrow(new IllegalStateException("db down"));

    assertThatCode(sweeper::sweepOnce).doesNotThrowAnyException();
    verifyNoInteractions(walletPort, saga);
  }

  @Test
  @DisplayName("Unexpected claimed status is contained per row and never calls the wallet")
  void unexpectedClaimedStatusIsContained() {
    stubClaim(claim(RoundStatus.SETTLED, null, null, 0));

    assertThatCode(sweeper::sweepOnce).doesNotThrowAnyException();
    verifyNoInteractions(walletPort, saga);
  }

  @Test
  @DisplayName("WAGER_UNKNOWN transient preserves a future persisted due and records lease loss")
  void transientPreservesFuturePersistedDueAndLeaseLoss() {
    Instant persistedDue = T0.plus(Duration.ofMinutes(10));
    stubClaim(claim(RoundStatus.WAGER_UNKNOWN, null, persistedDue, 0));
    when(walletPort.lookupWager(any())).thenReturn(LookupOutcome.TransientFailure.INSTANCE);
    when(saga.markWagerUnknown(any(RoundFence.class), eq(persistedDue))).thenReturn(guarded(false));

    sweeper.sweepOnce();

    verify(saga).markWagerUnknown(any(RoundFence.class), eq(persistedDue));
    assertThat(outcomeCount("lease_lost")).isEqualTo(1.0);
    assertThat(outcomeCount("wager_unknown")).isZero();
  }

  @Test
  @DisplayName("WAGER_UNKNOWN transient with null persisted due uses shared backoff(attemptCount)")
  void transientWithNullPersistedDueUsesBackoff() {
    stubClaim(claim(RoundStatus.WAGER_UNKNOWN, null, null, 1));
    when(walletPort.lookupWager(any())).thenReturn(LookupOutcome.TransientFailure.INSTANCE);
    Instant expected = T0.plus(RoundSaga.backoff(1));
    when(saga.markWagerUnknown(any(RoundFence.class), eq(expected))).thenReturn(guarded(true));

    sweeper.sweepOnce();

    verify(saga).markWagerUnknown(any(RoundFence.class), eq(expected));
    assertThat(outcomeCount("wager_unknown")).isEqualTo(1.0);
  }

  @Test
  @DisplayName("Zero-row single-commit RNG finish records lease loss and never pays out")
  void zeroRowSingleCommitRecordsLeaseLoss() {
    stubClaim(claim(RoundStatus.WAGER_UNKNOWN, null, T0, 0));
    when(walletPort.lookupWager(any())).thenReturn(new LookupOutcome.Found(9_900L));
    when(saga.settleConfirmedWager(any(), any(), eq(20L), eq(9_900L), anyString(), any(), any()))
        .thenReturn(new RngCommit(false, roundSnapshot(), 0L));

    sweeper.sweepOnce();

    verify(walletPort, never()).payout(any());
    assertThat(outcomeCount("lease_lost")).isEqualTo(1.0);
    assertThat(outcomeCount("settled")).isZero();
  }

  @Test
  @DisplayName("PAYOUT_PENDING with null or non-positive total win is contained and never posts")
  void payoutPendingMissingWinIsContained() {
    stubClaim(claim(RoundStatus.PAYOUT_PENDING, null, T0, 0));

    assertThatCode(sweeper::sweepOnce).doesNotThrowAnyException();
    verifyNoInteractions(walletPort, saga);

    stubClaim(claim(RoundStatus.PAYOUT_PENDING, 0L, T0, 0));
    assertThatCode(sweeper::sweepOnce).doesNotThrowAnyException();
    verifyNoInteractions(walletPort, saga);
  }

  @Test
  @DisplayName("Zero-row payout reconciliation finish records lease loss")
  void zeroRowPayoutReconciliationRecordsLeaseLoss() {
    stubClaim(claim(RoundStatus.PAYOUT_PENDING, 5_000L, T0, 0));
    when(walletPort.payout(any())).thenReturn(PayoutOutcome.NonRetryable.INSTANCE);
    when(saga.markReconciliationRequired(any(RoundFence.class))).thenReturn(guarded(false));

    sweeper.sweepOnce();

    verify(saga).markReconciliationRequired(any(RoundFence.class));
    assertThat(outcomeCount("lease_lost")).isEqualTo(1.0);
    assertThat(registry.find(SlotMetrics.SWEEPER_RECONCILIATION_COUNTER).counter()).isNull();
  }
}
