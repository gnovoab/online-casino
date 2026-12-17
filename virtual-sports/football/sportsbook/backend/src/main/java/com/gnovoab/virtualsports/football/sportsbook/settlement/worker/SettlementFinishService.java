package com.gnovoab.virtualsports.football.sportsbook.settlement.worker;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetStateMachine;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;
import com.gnovoab.virtualsports.football.sportsbook.config.SettlementProperties;
import com.gnovoab.virtualsports.football.sportsbook.settlement.OutboxOperation;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementOutboxRepository;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementOutboxRow;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Short finish transactions after a wallet settlement call. Global lock order is preserved: bets
 * FOR UPDATE first, then the settlement_outbox row guarded by the claim lease token.
 */
@Service
public class SettlementFinishService {

  private final SettlementOutboxRepository outbox;
  private final BetStateMachine betStateMachine;
  private final SettlementProperties properties;
  private final OpsAlert opsAlert;

  public SettlementFinishService(
      SettlementOutboxRepository outbox,
      BetStateMachine betStateMachine,
      SettlementProperties properties,
      OpsAlert opsAlert) {
    this.outbox = outbox;
    this.betStateMachine = betStateMachine;
    this.properties = properties;
    this.opsAlert = opsAlert;
  }

  @Transactional
  public boolean finishSuccess(SettlementOutboxRow claimed, Instant now) {
    UUID token = claimed.leaseToken();
    if (token == null) {
      return false;
    }
    Optional<com.gnovoab.virtualsports.football.sportsbook.bet.BetRow> lockedBet =
        betStateMachine.lockForUpdate(claimed.betId());
    if (lockedBet.isEmpty()) {
      return false;
    }
    Optional<SettlementOutboxRow> lockedOutbox = outbox.lockForUpdateById(claimed.id());
    if (!leaseMatches(lockedOutbox, token)) {
      return false;
    }
    boolean transitioned =
        switch (claimed.operation()) {
          case PAYOUT -> betStateMachine.markSettledWon(claimed.betId(), now);
          case REFUND ->
              claimed.refundReason() == RefundReason.VOID
                  ? betStateMachine.markSettledVoid(claimed.betId(), now)
                  : betStateMachine.markRejectedRefunded(claimed.betId(), now);
        };
    if (!transitioned) {
      outbox.markReconciliationRequired(claimed.id(), token, "BET_STATE_MISMATCH");
      betStateMachine.markReconciliationRequired(claimed.betId(), now);
      opsAlert.error("SETTLEMENT_BET_STATE_MISMATCH", claimed.betId().toString());
      return false;
    }
    return outbox.completeDone(claimed.id(), token, now);
  }

  @Transactional
  public boolean finishRetryable(
      SettlementOutboxRow claimed,
      String errorCode,
      @Nullable Integer retryAfterSeconds,
      Instant now) {
    UUID token = claimed.leaseToken();
    if (token == null) {
      return false;
    }
    Optional<com.gnovoab.virtualsports.football.sportsbook.bet.BetRow> lockedBet =
        betStateMachine.lockForUpdate(claimed.betId());
    if (lockedBet.isEmpty()) {
      return false;
    }
    Optional<SettlementOutboxRow> lockedOutbox = outbox.lockForUpdateById(claimed.id());
    if (!leaseMatches(lockedOutbox, token)) {
      return false;
    }
    SettlementOutboxRow current = lockedOutbox.get();
    Duration delay;
    if (retryAfterSeconds != null && retryAfterSeconds > 0) {
      delay = Duration.ofSeconds(retryAfterSeconds);
    } else {
      long multiplier = 1L << Math.min(current.attemptCount(), 20);
      delay = properties.retryBaseBackoff().multipliedBy(multiplier);
      if (delay.compareTo(properties.retryMaxBackoff()) > 0) {
        delay = properties.retryMaxBackoff();
      }
    }
    return outbox.markRetry(claimed.id(), token, now, now.plus(delay), errorCode);
  }

  @Transactional
  public boolean finishTerminal(
      SettlementOutboxRow claimed, String errorCode, Instant now, boolean haltBound) {
    UUID token = claimed.leaseToken();
    if (token == null) {
      return false;
    }
    Optional<com.gnovoab.virtualsports.football.sportsbook.bet.BetRow> lockedBet =
        betStateMachine.lockForUpdate(claimed.betId());
    if (lockedBet.isEmpty()) {
      return false;
    }
    Optional<SettlementOutboxRow> lockedOutbox = outbox.lockForUpdateById(claimed.id());
    if (!leaseMatches(lockedOutbox, token)) {
      return false;
    }
    boolean updated = outbox.markReconciliationRequired(claimed.id(), token, errorCode);
    betStateMachine.markReconciliationRequired(claimed.betId(), now);
    opsAlert.error(
        haltBound ? "SETTLEMENT_HALT_20H" : "SETTLEMENT_RECONCILIATION_REQUIRED",
        claimed.betId().toString());
    return updated;
  }

  private static boolean leaseMatches(
      Optional<SettlementOutboxRow> lockedOutbox, @Nullable UUID claimedToken) {
    return lockedOutbox.isPresent()
        && lockedOutbox.get().status()
            == com.gnovoab.virtualsports.football.sportsbook.settlement.OutboxStatus.IN_FLIGHT
        && claimedToken != null
        && claimedToken.equals(lockedOutbox.get().leaseToken());
  }

  /** Expected bet status for an operation/reason (diagnostic/test helper). */
  public static BetStatus expectedBetStatus(
      OutboxOperation operation, @Nullable RefundReason reason) {
    if (operation == OutboxOperation.PAYOUT) {
      return BetStatus.SETTLED_WIN_PAYOUT_PENDING;
    }
    return reason == RefundReason.VOID
        ? BetStatus.SETTLED_VOID_REFUND_PENDING
        : BetStatus.REJECTED_REFUND_PENDING;
  }
}
