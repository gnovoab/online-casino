package com.gnovoab.casino.slot.round.saga;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.slot.math.config.LoadedMathPack;
import com.gnovoab.casino.slot.math.config.MathCatalog;
import com.gnovoab.casino.slot.math.kernel.PaylineSlotEvaluator;
import com.gnovoab.casino.slot.math.kernel.SlotEvaluator;
import com.gnovoab.casino.slot.round.GameRound;
import com.gnovoab.casino.slot.round.RoundStatus;
import com.gnovoab.casino.slot.round.persistence.RoundPersistence;
import com.gnovoab.casino.slot.testsupport.ControllableRng;
import com.gnovoab.casino.slot.testsupport.MutableClock;
import com.gnovoab.casino.slot.testsupport.TestMathCatalog;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("RoundSaga — shared guarded transitions and single-commit RNG orchestration")
class RoundSagaTest {

  private static final Instant T0 = Instant.parse("2026-12-17T12:00:00Z");
  private static final String GAME_ID = "classic-3reel";
  private static final String KEY = "idem-key-0001";
  private static final String HASH = "a".repeat(64);

  private final MathCatalog catalog = TestMathCatalog.catalog();
  private final SlotEvaluator evaluator = new PaylineSlotEvaluator();
  private final LoadedMathPack loadedPack =
      catalog.packs().find("classic-3reel", "1.0.0").orElseThrow();

  private MutableClock clock;
  private ControllableRng rng;
  private RoundPersistence persistence;
  private RoundSaga saga;
  private UUID roundId;
  private UUID playerId;
  private UUID token;

  @BeforeEach
  void setUp() {
    clock = new MutableClock(T0);
    rng = new ControllableRng();
    rng.resetLosing();
    persistence = mock(RoundPersistence.class);
    saga = new RoundSaga(persistence, evaluator, rng, clock);
    roundId = UUID.randomUUID();
    playerId = UUID.randomUUID();
    token = UUID.randomUUID();
  }

  private static GameRound round(
      UUID id,
      UUID player,
      RoundStatus status,
      @Nullable Long totalWin,
      @Nullable String stepsJson,
      @Nullable String failureCode,
      @Nullable Integer failureHttpStatus) {
    return new GameRound(
        id,
        player,
        GAME_ID,
        KEY,
        HASH,
        status,
        20L,
        100L,
        totalWin,
        totalWin == null ? null : "classic-3reel",
        totalWin == null ? null : "1.0.0",
        totalWin == null ? null : "mathhash",
        stepsJson,
        totalWin == null ? null : 9_900L,
        null,
        failureCode,
        failureHttpStatus,
        0,
        null,
        null,
        null,
        null,
        T0,
        T0,
        null);
  }

  @Test
  @DisplayName("Shared backoff schedule is 30s, 1m, 2m, 5m, 15m cap and clamps negative inputs")
  void sharedBackoffSchedule() {
    assertThat(RoundSaga.backoff(0)).isEqualTo(java.time.Duration.ofSeconds(30));
    assertThat(RoundSaga.backoff(1)).isEqualTo(java.time.Duration.ofMinutes(1));
    assertThat(RoundSaga.backoff(2)).isEqualTo(java.time.Duration.ofMinutes(2));
    assertThat(RoundSaga.backoff(3)).isEqualTo(java.time.Duration.ofMinutes(5));
    assertThat(RoundSaga.backoff(4)).isEqualTo(java.time.Duration.ofMinutes(15));
    assertThat(RoundSaga.backoff(5)).isEqualTo(java.time.Duration.ofMinutes(15));
    assertThat(RoundSaga.backoff(99)).isEqualTo(java.time.Duration.ofMinutes(15));
    assertThat(RoundSaga.backoff(-1)).isEqualTo(java.time.Duration.ofSeconds(30));
  }

  @Test
  @DisplayName("Zero-win confirmed wager commits SETTLED via guarded single-commit RNG")
  void settleConfirmedWagerZeroWin() {
    GameRound settled = round(roundId, playerId, RoundStatus.SETTLED, 0L, "[]", null, null);
    when(persistence.commitWagerConfirmedSettled(
            eq(roundId),
            eq(RoundStatus.INITIATED),
            eq(token),
            eq(T0),
            eq(9_900L),
            eq(0L),
            anyString(),
            eq("classic-3reel"),
            eq("1.0.0"),
            eq(loadedPack.mathHash())))
        .thenReturn(1);
    when(persistence.findById(roundId)).thenReturn(Optional.of(settled));

    RngCommit commit =
        saga.settleConfirmedWager(
            new RoundFence(roundId, RoundStatus.INITIATED, token),
            loadedPack,
            20L,
            9_900L,
            "handler-1",
            T0.plusSeconds(60),
            T0.plusSeconds(60));

    assertThat(commit.applied()).isTrue();
    assertThat(commit.totalWinMinorUnits()).isZero();
    assertThat(commit.round().status()).isEqualTo(RoundStatus.SETTLED);
    assertThat(rng.invocations()).isEqualTo(3);
    verify(persistence, never())
        .commitWagerConfirmedPayoutPending(
            any(),
            any(),
            any(),
            any(),
            anyLong(),
            anyLong(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            any(),
            any());
  }

  @Test
  @DisplayName("Winning wager resolves from WAGER_UNKNOWN sweep fence to PAYOUT_PENDING")
  void settleConfirmedWagerWinningFromWagerUnknown() {
    rng.resetWinningBellTripleCoin20();
    GameRound pending =
        round(roundId, playerId, RoundStatus.PAYOUT_PENDING, 5_000L, "[]", null, null);
    when(persistence.commitWagerConfirmedPayoutPending(
            eq(roundId),
            eq(RoundStatus.WAGER_UNKNOWN),
            eq(token),
            eq(T0),
            eq(9_900L),
            eq(5_000L),
            anyString(),
            eq("classic-3reel"),
            eq("1.0.0"),
            eq(loadedPack.mathHash()),
            eq("replica-1"),
            eq(T0.plusSeconds(300)),
            eq(T0.plusSeconds(300))))
        .thenReturn(1);
    when(persistence.findById(roundId)).thenReturn(Optional.of(pending));

    RngCommit commit =
        saga.settleConfirmedWager(
            new RoundFence(roundId, RoundStatus.WAGER_UNKNOWN, token),
            loadedPack,
            20L,
            9_900L,
            "replica-1",
            T0.plusSeconds(300),
            T0.plusSeconds(300));

    assertThat(commit.applied()).isTrue();
    assertThat(commit.totalWinMinorUnits()).isEqualTo(5_000L);
    assertThat(commit.round().status()).isEqualTo(RoundStatus.PAYOUT_PENDING);
    assertThat(rng.invocations()).isEqualTo(3);
    verify(persistence, never())
        .commitWagerConfirmedSettled(
            any(),
            any(),
            any(),
            any(),
            anyLong(),
            anyLong(),
            anyString(),
            anyString(),
            anyString(),
            anyString());
  }

  @Test
  @DisplayName("Zero-row RNG commit re-reads persisted state and reports not applied")
  void settleConfirmedWagerGuardedRace() {
    GameRound alreadyResolved = round(roundId, playerId, RoundStatus.SETTLED, 0L, "[]", null, null);
    when(persistence.commitWagerConfirmedSettled(
            eq(roundId),
            eq(RoundStatus.INITIATED),
            eq(token),
            eq(T0),
            eq(9_900L),
            eq(0L),
            anyString(),
            anyString(),
            anyString(),
            anyString()))
        .thenReturn(0);
    when(persistence.findById(roundId)).thenReturn(Optional.of(alreadyResolved));

    RngCommit commit =
        saga.settleConfirmedWager(
            new RoundFence(roundId, RoundStatus.INITIATED, token),
            loadedPack,
            20L,
            9_900L,
            "handler-1",
            T0.plusSeconds(60),
            T0.plusSeconds(60));

    assertThat(commit.applied()).isFalse();
    assertThat(commit.totalWinMinorUnits()).isZero();
    assertThat(commit.round()).isEqualTo(alreadyResolved);
    assertThat(rng.invocations()).isEqualTo(3);
  }

  @Test
  @DisplayName("Zero-row winning RNG commit exposes no discarded win and leaves payout gated")
  void settleConfirmedWagerGuardedRaceDoesNotExposeDiscardedWin() {
    rng.resetWinningBellTripleCoin20();
    GameRound alreadyResolved =
        round(roundId, playerId, RoundStatus.PAYOUT_PENDING, 5_000L, "[]", null, null);
    when(persistence.commitWagerConfirmedPayoutPending(
            eq(roundId),
            eq(RoundStatus.INITIATED),
            eq(token),
            eq(T0),
            eq(9_900L),
            eq(5_000L),
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            eq("handler-1"),
            eq(T0.plusSeconds(60)),
            eq(T0.plusSeconds(60))))
        .thenReturn(0);
    when(persistence.findById(roundId)).thenReturn(Optional.of(alreadyResolved));

    RngCommit commit =
        saga.settleConfirmedWager(
            new RoundFence(roundId, RoundStatus.INITIATED, token),
            loadedPack,
            20L,
            9_900L,
            "handler-1",
            T0.plusSeconds(60),
            T0.plusSeconds(60));

    assertThat(commit.applied()).isFalse();
    assertThat(commit.totalWinMinorUnits()).isZero();
    assertThat(commit.round()).isEqualTo(alreadyResolved);
    assertThat(rng.invocations()).isEqualTo(3);
  }

  @Test
  @DisplayName("All guarded finish transitions apply on match and re-read on zero rows")
  void guardedFinishTransitions() {
    GameRound unknown = round(roundId, playerId, RoundStatus.WAGER_UNKNOWN, null, null, null, null);
    when(persistence.markWagerUnknown(
            eq(roundId), eq(RoundStatus.INITIATED), eq(token), eq(T0), eq(T0.plusSeconds(30))))
        .thenReturn(1);
    when(persistence.findById(roundId)).thenReturn(Optional.of(unknown));
    GuardedTransition unknownTransition =
        saga.markWagerUnknown(
            new RoundFence(roundId, RoundStatus.INITIATED, token), T0.plusSeconds(30));
    assertThat(unknownTransition.applied()).isTrue();
    assertThat(unknownTransition.round().status()).isEqualTo(RoundStatus.WAGER_UNKNOWN);

    GameRound failed =
        round(roundId, playerId, RoundStatus.FAILED, null, null, "SELF_EXCLUDED", 403);
    when(persistence.markFailed(
            eq(roundId),
            eq(RoundStatus.INITIATED),
            eq(token),
            eq(T0),
            eq("SELF_EXCLUDED"),
            eq(403)))
        .thenReturn(1);
    when(persistence.findById(roundId)).thenReturn(Optional.of(failed));
    GuardedTransition failedTransition =
        saga.markFailed(
            new RoundFence(roundId, RoundStatus.INITIATED, token), "SELF_EXCLUDED", 403);
    assertThat(failedTransition.applied()).isTrue();
    assertThat(failedTransition.round().status()).isEqualTo(RoundStatus.FAILED);

    GameRound settled = round(roundId, playerId, RoundStatus.SETTLED, 5_000L, "[]", null, null);
    when(persistence.settlePayout(
            eq(roundId), eq(RoundStatus.PAYOUT_PENDING), eq(token), eq(T0), eq(14_900L)))
        .thenReturn(1);
    when(persistence.findById(roundId)).thenReturn(Optional.of(settled));
    GuardedTransition settledTransition =
        saga.settlePayout(new RoundFence(roundId, RoundStatus.PAYOUT_PENDING, token), 14_900L);
    assertThat(settledTransition.applied()).isTrue();
    assertThat(settledTransition.round().status()).isEqualTo(RoundStatus.SETTLED);

    GameRound pending =
        round(roundId, playerId, RoundStatus.PAYOUT_PENDING, 5_000L, "[]", null, null);
    when(persistence.releasePayoutTransient(
            eq(roundId), eq(RoundStatus.PAYOUT_PENDING), eq(token), eq(T0), eq(T0.plusSeconds(30))))
        .thenReturn(1);
    when(persistence.findById(roundId)).thenReturn(Optional.of(pending));
    GuardedTransition transientTransition =
        saga.releasePayoutTransient(
            new RoundFence(roundId, RoundStatus.PAYOUT_PENDING, token), T0.plusSeconds(30));
    assertThat(transientTransition.applied()).isTrue();
    assertThat(transientTransition.round().status()).isEqualTo(RoundStatus.PAYOUT_PENDING);

    GameRound reconciliation =
        round(roundId, playerId, RoundStatus.RECONCILIATION_REQUIRED, 5_000L, "[]", null, null);
    when(persistence.markReconciliationRequired(
            eq(roundId), eq(RoundStatus.PAYOUT_PENDING), eq(token), eq(T0)))
        .thenReturn(1);
    when(persistence.findById(roundId)).thenReturn(Optional.of(reconciliation));
    GuardedTransition reconciliationTransition =
        saga.markReconciliationRequired(new RoundFence(roundId, RoundStatus.PAYOUT_PENDING, token));
    assertThat(reconciliationTransition.applied()).isTrue();
    assertThat(reconciliationTransition.round().status())
        .isEqualTo(RoundStatus.RECONCILIATION_REQUIRED);
  }

  @Test
  @DisplayName("Zero-row guarded finishes report not applied and never overwrite persisted state")
  void guardedFinishRaceReReadsPersistedState() {
    GameRound resolved = round(roundId, playerId, RoundStatus.SETTLED, 5_000L, "[]", null, null);
    when(persistence.markWagerUnknown(
            eq(roundId), eq(RoundStatus.INITIATED), eq(token), eq(T0), eq(T0.plusSeconds(30))))
        .thenReturn(0);
    when(persistence.markFailed(
            eq(roundId),
            eq(RoundStatus.INITIATED),
            eq(token),
            eq(T0),
            eq("WAGER_NOT_COMMITTED"),
            eq(503)))
        .thenReturn(0);
    when(persistence.settlePayout(
            eq(roundId), eq(RoundStatus.PAYOUT_PENDING), eq(token), eq(T0), eq(14_900L)))
        .thenReturn(0);
    when(persistence.releasePayoutTransient(
            eq(roundId), eq(RoundStatus.PAYOUT_PENDING), eq(token), eq(T0), eq(T0.plusSeconds(30))))
        .thenReturn(0);
    when(persistence.markReconciliationRequired(
            eq(roundId), eq(RoundStatus.PAYOUT_PENDING), eq(token), eq(T0)))
        .thenReturn(0);
    when(persistence.findById(roundId)).thenReturn(Optional.of(resolved));

    RoundFence initiated = new RoundFence(roundId, RoundStatus.INITIATED, token);
    RoundFence payout = new RoundFence(roundId, RoundStatus.PAYOUT_PENDING, token);
    GuardedTransition unknownRace = saga.markWagerUnknown(initiated, T0.plusSeconds(30));
    GuardedTransition failedRace = saga.markFailed(initiated, "WAGER_NOT_COMMITTED", 503);
    GuardedTransition settledRace = saga.settlePayout(payout, 14_900L);
    GuardedTransition transientRace = saga.releasePayoutTransient(payout, T0.plusSeconds(30));
    GuardedTransition reconciliationRace = saga.markReconciliationRequired(payout);
    assertThat(unknownRace.applied()).isFalse();
    assertThat(failedRace.applied()).isFalse();
    assertThat(settledRace.applied()).isFalse();
    assertThat(transientRace.applied()).isFalse();
    assertThat(reconciliationRace.applied()).isFalse();
    assertThat(unknownRace.round()).isEqualTo(resolved);
    assertThat(failedRace.round()).isEqualTo(resolved);
    assertThat(settledRace.round()).isEqualTo(resolved);
    assertThat(transientRace.round()).isEqualTo(resolved);
    assertThat(reconciliationRace.round()).isEqualTo(resolved);
    assertThat(rng.invocations()).isZero();
  }

  @Test
  @DisplayName("Clock injection drives guarded write timestamps and missing reload fails fast")
  void injectedClockAndMissingPersistedRound() {
    clock.set(T0.plusSeconds(17));
    GameRound unknown = round(roundId, playerId, RoundStatus.WAGER_UNKNOWN, null, null, null, null);
    when(persistence.markWagerUnknown(
            eq(roundId),
            eq(RoundStatus.WAGER_UNKNOWN),
            eq(token),
            eq(T0.plusSeconds(17)),
            eq(T0.plusSeconds(47))))
        .thenReturn(1);
    when(persistence.findById(roundId)).thenReturn(Optional.of(unknown));

    GuardedTransition transition =
        saga.markWagerUnknown(
            new RoundFence(roundId, RoundStatus.WAGER_UNKNOWN, token), T0.plusSeconds(47));
    assertThat(transition.applied()).isTrue();

    UUID missing = UUID.randomUUID();
    when(persistence.findById(missing)).thenReturn(Optional.empty());
    assertThatThrownBy(() -> saga.reload(missing))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Persisted round not found");
  }
}
