package com.gnovoab.casino.slot.round.saga;

import com.gnovoab.casino.slot.math.RngPort;
import com.gnovoab.casino.slot.math.config.LoadedMathPack;
import com.gnovoab.casino.slot.math.kernel.BetContext;
import com.gnovoab.casino.slot.math.kernel.Evaluation;
import com.gnovoab.casino.slot.math.kernel.SlotEvaluator;
import com.gnovoab.casino.slot.round.GameRound;
import com.gnovoab.casino.slot.round.StepJsonCodec;
import com.gnovoab.casino.slot.round.persistence.RoundPersistence;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Focused shared saga seam for guarded round transitions and single-commit RNG orchestration
 * (ADR-SL-02/05/06, §8.3/§8.4). Called by {@code RoundService} now and by the sweeper from Slice 3.
 * Every write is fenced on expected status + caller lease token; a zero-row guarded update is never
 * retried or overwritten and instead re-reads the persisted state. No HTTP or wallet call is ever
 * made here.
 */
public final class RoundSaga {

  private static final long[] BACKOFF_SECONDS = {30L, 60L, 120L, 300L, 900L};

  private final RoundPersistence persistence;
  private final SlotEvaluator evaluator;
  private final RngPort rngPort;
  private final Clock clock;

  public RoundSaga(
      RoundPersistence persistence, SlotEvaluator evaluator, RngPort rngPort, Clock clock) {
    this.persistence = persistence;
    this.evaluator = evaluator;
    this.rngPort = rngPort;
    this.clock = clock;
  }

  /**
   * Shared per-round exponential backoff schedule (ADR-SL-08): {@code 30s → 1m → 2m → 5m → 15m
   * cap}, indexed by the round's persisted {@code attempt_count} before this evaluation. The sync
   * entry backoff ({@code slot.rounds.initial-wager-backoff-seconds}) is a compatibility alias
   * validated to equal stage 0 of this single schedule (N4).
   */
  public static Duration backoff(int attemptCount) {
    int index = Math.max(0, Math.min(attemptCount, BACKOFF_SECONDS.length - 1));
    return Duration.ofSeconds(BACKOFF_SECONDS[index]);
  }

  /**
   * Evaluates the round in memory and commits the RNG outcome in one guarded update from either
   * {@code INITIATED} (sync path) or {@code WAGER_UNKNOWN} (sweeper path), fenced on the expected
   * status and lease token. Per ADR-SL-05 the kernel evaluation precedes the lock-free guarded
   * commit: a zero-row update (stale fence or already-resolved row) discards the unpersisted
   * evaluation, returns {@code applied=false} and {@code totalWinMinorUnits=0L}, and never persists
   * steps/win or triggers a payout, so only the winning commit resolves the round (AC-RND-14).
   */
  public RngCommit settleConfirmedWager(
      RoundFence fence,
      LoadedMathPack loadedPack,
      long coinValueMinorUnits,
      long balanceAfterWagerMinorUnits,
      String leaseOwner,
      Instant lockedUntil,
      Instant nextRetryAt) {
    Evaluation evaluation =
        evaluator.evaluate(loadedPack.pack(), new BetContext(coinValueMinorUnits), rngPort);
    long totalWinMinorUnits = evaluation.totalWinMinorUnits();
    String stepsJson = StepJsonCodec.toJson(evaluation.steps());
    String mathModelId = loadedPack.pack().mathModelId();
    String mathVersion = loadedPack.pack().version();
    String mathHash = loadedPack.mathHash();
    Instant now = clock.instant();
    int updated;
    if (totalWinMinorUnits == 0L) {
      updated =
          persistence.commitWagerConfirmedSettled(
              fence.roundId(),
              fence.expectedStatus(),
              fence.leaseToken(),
              now,
              balanceAfterWagerMinorUnits,
              0L,
              stepsJson,
              mathModelId,
              mathVersion,
              mathHash);
    } else {
      updated =
          persistence.commitWagerConfirmedPayoutPending(
              fence.roundId(),
              fence.expectedStatus(),
              fence.leaseToken(),
              now,
              balanceAfterWagerMinorUnits,
              totalWinMinorUnits,
              stepsJson,
              mathModelId,
              mathVersion,
              mathHash,
              leaseOwner,
              lockedUntil,
              nextRetryAt);
    }
    boolean applied = updated == 1;
    return new RngCommit(applied, reload(fence.roundId()), applied ? totalWinMinorUnits : 0L);
  }

  public GuardedTransition markWagerUnknown(RoundFence fence, Instant nextRetryAt) {
    int updated =
        persistence.markWagerUnknown(
            fence.roundId(),
            fence.expectedStatus(),
            fence.leaseToken(),
            clock.instant(),
            nextRetryAt);
    return transition(updated, fence.roundId());
  }

  public GuardedTransition markFailed(RoundFence fence, String failureCode, int failureHttpStatus) {
    int updated =
        persistence.markFailed(
            fence.roundId(),
            fence.expectedStatus(),
            fence.leaseToken(),
            clock.instant(),
            failureCode,
            failureHttpStatus);
    return transition(updated, fence.roundId());
  }

  public GuardedTransition settlePayout(RoundFence fence, long balanceAfterPayoutMinorUnits) {
    int updated =
        persistence.settlePayout(
            fence.roundId(),
            fence.expectedStatus(),
            fence.leaseToken(),
            clock.instant(),
            balanceAfterPayoutMinorUnits);
    return transition(updated, fence.roundId());
  }

  public GuardedTransition releasePayoutTransient(RoundFence fence, Instant nextRetryAt) {
    int updated =
        persistence.releasePayoutTransient(
            fence.roundId(),
            fence.expectedStatus(),
            fence.leaseToken(),
            clock.instant(),
            nextRetryAt);
    return transition(updated, fence.roundId());
  }

  public GuardedTransition markReconciliationRequired(RoundFence fence) {
    int updated =
        persistence.markReconciliationRequired(
            fence.roundId(), fence.expectedStatus(), fence.leaseToken(), clock.instant());
    return transition(updated, fence.roundId());
  }

  /** Re-reads a persisted round snapshot (used on lease loss and zero-row guarded writes). */
  public GameRound reload(UUID roundId) {
    return persistence
        .findById(roundId)
        .orElseThrow(() -> new IllegalStateException("Persisted round not found"));
  }

  private GuardedTransition transition(int updated, UUID roundId) {
    return new GuardedTransition(updated == 1, reload(roundId));
  }
}
