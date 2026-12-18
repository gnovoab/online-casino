package com.gnovoab.casino.slot.round.sweeper;

import com.gnovoab.casino.slot.math.config.GameCatalog;
import com.gnovoab.casino.slot.math.config.LoadedMathPack;
import com.gnovoab.casino.slot.math.config.MathPackCatalog;
import com.gnovoab.casino.slot.math.kernel.GameDescriptor;
import com.gnovoab.casino.slot.round.RoundStatus;
import com.gnovoab.casino.slot.round.persistence.ClaimedRound;
import com.gnovoab.casino.slot.round.persistence.RoundPersistence;
import com.gnovoab.casino.slot.round.saga.GuardedTransition;
import com.gnovoab.casino.slot.round.saga.RngCommit;
import com.gnovoab.casino.slot.round.saga.RoundFence;
import com.gnovoab.casino.slot.round.saga.RoundSaga;
import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.walletclient.LookupOutcome;
import com.gnovoab.casino.slot.walletclient.PayoutCommand;
import com.gnovoab.casino.slot.walletclient.PayoutOutcome;
import com.gnovoab.casino.slot.walletclient.WagerLookupCommand;
import com.gnovoab.casino.slot.walletclient.WalletPort;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Multi-replica leased reconciliation sweeper (REQ-SL-005, ADR-SL-08, architecture §10). Each poll
 * claims bounded due rows through {@link RoundPersistence#claimDueRounds} (lease committed before
 * any HTTP), performs read-only wager lookup or same-key payout retry outside any transaction, and
 * finishes every transition through the shared {@link RoundSaga} guarded methods. No HTTP call and
 * no RNG evaluation ever happens while a DB transaction is open.
 */
public final class RoundSweeper {

  private static final Logger LOG = LoggerFactory.getLogger(RoundSweeper.class);
  private static final AtomicInteger THREAD_COUNTER = new AtomicInteger();
  private static final Duration STUCK_WARN_AGE = Duration.ofHours(1);
  private static final Duration HALT_AGE = Duration.ofHours(20);
  private static final String FAILURE_WAGER_NOT_COMMITTED = "WAGER_NOT_COMMITTED";
  private static final int FAILURE_HTTP_STATUS = 503;

  private final RoundPersistence persistence;
  private final RoundSaga saga;
  private final WalletPort walletPort;
  private final GameCatalog gameCatalog;
  private final MathPackCatalog mathPackCatalog;
  private final Clock clock;
  private final SlotMetrics metrics;
  private final SweeperSettings settings;
  private final String replicaId;
  private final ExecutorService workers;

  public RoundSweeper(
      RoundPersistence persistence,
      RoundSaga saga,
      WalletPort walletPort,
      GameCatalog gameCatalog,
      MathPackCatalog mathPackCatalog,
      Clock clock,
      SlotMetrics metrics,
      SweeperSettings settings) {
    this.persistence = Objects.requireNonNull(persistence, "persistence");
    this.saga = Objects.requireNonNull(saga, "saga");
    this.walletPort = Objects.requireNonNull(walletPort, "walletPort");
    this.gameCatalog = Objects.requireNonNull(gameCatalog, "gameCatalog");
    this.mathPackCatalog = Objects.requireNonNull(mathPackCatalog, "mathPackCatalog");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.metrics = Objects.requireNonNull(metrics, "metrics");
    this.settings = Objects.requireNonNull(settings, "settings");
    this.replicaId = "sweeper-" + UUID.randomUUID();
    this.workers =
        Executors.newFixedThreadPool(
            settings.concurrency(),
            runnable -> {
              Thread thread =
                  new Thread(runnable, "slot-sweeper-" + THREAD_COUNTER.incrementAndGet());
              thread.setDaemon(true);
              return thread;
            });
  }

  /** Scheduler entry point, active only when the conditional sweeper runtime config is enabled. */
  @Scheduled(fixedDelayString = "${slot.sweeper.poll-interval:30s}")
  public void scheduledSweep() {
    sweepOnce();
  }

  public void shutdown() {
    workers.shutdownNow();
  }

  /** Claims and processes one bounded batch. Public for deterministic tests and ops tooling. */
  public void sweepOnce() {
    Instant claimNow = clock.instant();
    List<ClaimedRound> claimed;
    try {
      claimed =
          persistence.claimDueRounds(
              claimNow, settings.leaseDuration(), replicaId, settings.batchSize());
    } catch (RuntimeException ex) {
      LOG.error("sweeper claim failed errorType={}", ex.getClass().getSimpleName());
      return;
    }
    if (claimed.isEmpty()) {
      return;
    }
    if (claimed.size() == 1 || settings.concurrency() == 1) {
      for (ClaimedRound claim : claimed) {
        processSafely(claim);
      }
      return;
    }
    List<Future<?>> futures = new ArrayList<>(claimed.size());
    for (ClaimedRound claim : claimed) {
      futures.add(workers.submit(() -> processSafely(claim)));
    }
    for (Future<?> future : futures) {
      try {
        future.get();
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        return;
      } catch (ExecutionException ex) {
        LOG.error("sweeper worker failed errorType={}", ex.getClass().getSimpleName());
      }
    }
  }

  private void processSafely(ClaimedRound claim) {
    try {
      process(claim);
    } catch (RuntimeException ex) {
      LOG.error(
          "sweeper row processing failed roundId={} status={} errorType={}",
          claim.roundId(),
          claim.status(),
          ex.getClass().getSimpleName());
    }
  }

  private void process(ClaimedRound claim) {
    Instant now = clock.instant();
    Duration age = Duration.between(claim.createdAt(), now);
    RoundFence fence = new RoundFence(claim.roundId(), claim.status(), claim.leaseToken());
    if (age.compareTo(HALT_AGE) >= 0) {
      GuardedTransition halt = saga.markReconciliationRequired(fence);
      recordReconciliation(halt, claim, "age_20h");
      return;
    }
    if (age.compareTo(STUCK_WARN_AGE) > 0) {
      metrics.recordSweeperStuck();
      LOG.warn(
          "sweeper stuck roundId={} status={} attemptCount={} ageSeconds={}",
          claim.roundId(),
          claim.status(),
          claim.attemptCount(),
          age.toSeconds());
    }
    if (claim.status() == RoundStatus.INITIATED || claim.status() == RoundStatus.WAGER_UNKNOWN) {
      reconcileWager(claim, fence);
      return;
    }
    if (claim.status() == RoundStatus.PAYOUT_PENDING) {
      retryPayout(claim, fence);
      return;
    }
    throw new IllegalStateException("Unexpected claimed round status: " + claim.status());
  }

  private void reconcileWager(ClaimedRound claim, RoundFence fence) {
    LookupOutcome outcome =
        walletPort.lookupWager(
            new WagerLookupCommand(
                claim.roundId(), claim.playerId(), claim.gameId(), claim.totalBetMinorUnits()));
    Instant now = clock.instant();
    switch (outcome) {
      case LookupOutcome.Found found -> settleConfirmedWager(claim, fence, found, now);
      case LookupOutcome.NotFound ignored -> handleLookupNotFound(claim, fence, now);
      case LookupOutcome.Mismatch ignored ->
          recordReconciliation(saga.markReconciliationRequired(fence), claim, "lookup_mismatch");
      case LookupOutcome.Unavailable ignored -> {
        LOG.error(
            "sweeper lookup_unavailable roundId={} status={}", claim.roundId(), claim.status());
        applyTransition(
            saga.markWagerUnknown(fence, nextRetryAfterLookupFailure(claim, now)),
            claim,
            "wager_unknown");
      }
      case LookupOutcome.TransientFailure ignored ->
          applyTransition(
              saga.markWagerUnknown(fence, nextRetryAfterLookupFailure(claim, now)),
              claim,
              "wager_unknown");
    }
  }

  private void settleConfirmedWager(
      ClaimedRound claim, RoundFence fence, LookupOutcome.Found found, Instant now) {
    LoadedMathPack loadedPack = requireActivePack(claim.gameId());
    Instant leaseUntil = now.plus(settings.leaseDuration());
    RngCommit commit =
        saga.settleConfirmedWager(
            fence,
            loadedPack,
            claim.coinValueMinorUnits(),
            found.balanceAfterMinorUnits(),
            claim.leaseOwner(),
            leaseUntil,
            leaseUntil);
    if (!commit.applied()) {
      recordLeaseLost(claim, "settle_confirmed_wager");
      return;
    }
    if (commit.totalWinMinorUnits() == 0L) {
      metrics.recordSweeperOutcome("settled");
      return;
    }
    PayoutOutcome payoutOutcome =
        walletPort.payout(
            new PayoutCommand(
                claim.roundId(),
                claim.playerId(),
                claim.gameId(),
                commit.totalWinMinorUnits(),
                "payout:" + claim.roundId()));
    finishPayout(
        claim,
        new RoundFence(claim.roundId(), RoundStatus.PAYOUT_PENDING, claim.leaseToken()),
        payoutOutcome,
        clock.instant());
  }

  private void handleLookupNotFound(ClaimedRound claim, RoundFence fence, Instant now) {
    if (claim.status() == RoundStatus.INITIATED) {
      Instant confirmationDue = now.plus(settings.wagerConfirmationWindow());
      applyTransition(saga.markWagerUnknown(fence, confirmationDue), claim, "wager_unknown");
      return;
    }
    applyTransition(
        saga.markFailed(fence, FAILURE_WAGER_NOT_COMMITTED, FAILURE_HTTP_STATUS), claim, "failed");
  }

  private Instant nextRetryAfterLookupFailure(ClaimedRound claim, Instant now) {
    Instant afterBackoff = now.plus(RoundSaga.backoff(claim.attemptCount()));
    if (claim.status() == RoundStatus.INITIATED) {
      Instant confirmationDue = claim.claimedAt().plus(settings.wagerConfirmationWindow());
      return afterBackoff.isAfter(confirmationDue) ? afterBackoff : confirmationDue;
    }
    Instant persistedDue = claim.scheduledRetryAt();
    return persistedDue != null && persistedDue.isAfter(afterBackoff) ? persistedDue : afterBackoff;
  }

  private void retryPayout(ClaimedRound claim, RoundFence fence) {
    Long totalWin = claim.totalWinMinorUnits();
    if (totalWin == null || totalWin <= 0L) {
      throw new IllegalStateException("PAYOUT_PENDING round is missing a positive total win");
    }
    PayoutOutcome payoutOutcome =
        walletPort.payout(
            new PayoutCommand(
                claim.roundId(),
                claim.playerId(),
                claim.gameId(),
                totalWin,
                "payout:" + claim.roundId()));
    finishPayout(claim, fence, payoutOutcome, clock.instant());
  }

  private void finishPayout(
      ClaimedRound claim, RoundFence fence, PayoutOutcome payoutOutcome, Instant now) {
    switch (payoutOutcome) {
      case PayoutOutcome.Confirmed confirmed ->
          applyTransition(
              saga.settlePayout(fence, confirmed.balanceAfterMinorUnits()), claim, "settled");
      case PayoutOutcome.TransientFailure ignored ->
          applyTransition(
              saga.releasePayoutTransient(fence, now.plus(RoundSaga.backoff(claim.attemptCount()))),
              claim,
              "payout_pending");
      case PayoutOutcome.NonRetryable ignored ->
          recordReconciliation(
              saga.markReconciliationRequired(fence), claim, "payout_nonretryable");
    }
  }

  private void applyTransition(GuardedTransition transition, ClaimedRound claim, String outcome) {
    if (transition.applied()) {
      metrics.recordSweeperOutcome(outcome);
      return;
    }
    recordLeaseLost(claim, outcome);
  }

  private void recordReconciliation(
      GuardedTransition transition, ClaimedRound claim, String reason) {
    if (!transition.applied()) {
      recordLeaseLost(claim, "reconciliation_required");
      return;
    }
    metrics.recordSweeperReconciliationRequired();
    metrics.recordSweeperOutcome("reconciliation_required");
    LOG.error(
        "sweeper reconciliation_required roundId={} status={} reason={}",
        claim.roundId(),
        claim.status(),
        reason);
  }

  private void recordLeaseLost(ClaimedRound claim, String attemptedOutcome) {
    metrics.recordSweeperOutcome("lease_lost");
    LOG.warn(
        "sweeper finish fenced roundId={} expectedStatus={} attemptedOutcome={}",
        claim.roundId(),
        claim.status(),
        attemptedOutcome);
  }

  private LoadedMathPack requireActivePack(String gameId) {
    GameDescriptor descriptor =
        gameCatalog
            .find(gameId)
            .orElseThrow(
                () -> new IllegalStateException("Claimed round references unknown gameId"));
    String mathModelId = descriptor.mathModelRef().mathModelId();
    String version = descriptor.mathModelRef().activeVersion();
    return mathPackCatalog
        .find(mathModelId, version)
        .orElseThrow(() ->
            new IllegalStateException(
                "Active math pack missing for claimed round game: " + gameId));
  }
}
