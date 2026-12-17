package com.gnovoab.virtualsports.football.sportsbook.settlement.worker;

import com.gnovoab.virtualsports.football.sportsbook.config.SettlementProperties;
import com.gnovoab.virtualsports.football.sportsbook.settlement.OutboxOperation;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementOutboxRow;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCreditOutcome;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletPayoutPort;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletRefundPort;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Rate-paced settlement dispatcher decoupled from Kafka and ingestion transactions. Claims due rows
 * with FOR UPDATE SKIP LOCKED and a fresh lease (committed before any HTTP), calls one wallet
 * operation per claimed row, then records the result in a short finish transaction. LOST bets have
 * no outbox row and therefore zero wallet calls.
 */
@Component
@ConditionalOnProperty(
    name = "football.workers.enabled",
    havingValue = "true",
    matchIfMissing = true)
public class SettlementDispatcher {

  private static final Logger LOG = LoggerFactory.getLogger(SettlementDispatcher.class);

  private final SettlementClaimService claimService;
  private final SettlementFinishService finishService;
  private final WalletPayoutPort payoutPort;
  private final WalletRefundPort refundPort;
  private final SettlementProperties properties;
  private final Clock clock;
  private final OpsAlert opsAlert;
  private final String leaseOwner = "settlement-" + UUID.randomUUID();

  private final boolean schedulingEnabled;

  public SettlementDispatcher(
      SettlementClaimService claimService,
      SettlementFinishService finishService,
      WalletPayoutPort payoutPort,
      WalletRefundPort refundPort,
      SettlementProperties properties,
      Clock clock,
      OpsAlert opsAlert,
      @Value("${football.workers.scheduling-enabled:true}") boolean schedulingEnabled) {
    this.schedulingEnabled = schedulingEnabled;
    this.claimService = claimService;
    this.finishService = finishService;
    this.payoutPort = payoutPort;
    this.refundPort = refundPort;
    this.properties = properties;
    this.clock = clock;
    this.opsAlert = opsAlert;
  }

  @Scheduled(fixedDelayString = "${football.settlement.poll-interval-ms:1000}")
  public void scheduledDispatch() {
    if (!schedulingEnabled) {
      return;
    }
    dispatchOnce();
  }

  /** Processes one claim batch; returns the number of claimed rows handled. */
  public int dispatchOnce() {
    Instant claimNow = clock.instant();
    List<SettlementOutboxRow> claimed =
        claimService.claimDue(claimNow, leaseOwner + ":" + UUID.randomUUID());
    int handled = 0;
    for (SettlementOutboxRow row : claimed) {
      try {
        process(row);
        handled++;
      } catch (RuntimeException ex) {
        // Lease remains IN_FLIGHT and expires for safe retry by any replica.
        LOG.warn("settlement_dispatch_deferred error={}", ex.getClass().getSimpleName());
      }
    }
    return handled;
  }

  private void process(SettlementOutboxRow row) {
    Instant now = clock.instant();
    Duration age = Duration.between(row.createdAt(), now);
    if (age.compareTo(properties.haltBefore()) >= 0) {
      finishService.finishTerminal(row, "RETRY_HALTED_20H", now, true);
      return;
    }
    if (age.compareTo(properties.warnAfter()) >= 0) {
      opsAlert.warn("SETTLEMENT_AGE_WARN", row.betId().toString());
    }
    WalletCallContext context =
        new WalletCallContext(row.correlationId(), row.traceParent(), row.traceState());
    WalletCreditOutcome outcome;
    if (row.operation() == OutboxOperation.PAYOUT) {
      outcome = payoutPort.payout(row.playerId(), row.betId(), row.amount(), context);
    } else {
      RefundReason reason = row.refundReason();
      if (reason == null) {
        finishService.finishTerminal(row, "INVALID_OUTBOX", now, false);
        return;
      }
      outcome = refundPort.refund(row.playerId(), row.betId(), row.amount(), reason, context);
    }
    switch (outcome) {
      case WalletCreditOutcome.Succeeded ignored ->
          finishService.finishSuccess(row, clock.instant());
      case WalletCreditOutcome.Retryable retryable -> handleRetryable(row, retryable);
      case WalletCreditOutcome.Rejected rejected ->
          finishService.finishTerminal(row, rejected.errorCode(), clock.instant(), false);
    }
  }

  private void handleRetryable(SettlementOutboxRow row, WalletCreditOutcome.Retryable retryable) {
    Instant now = clock.instant();
    String errorCode = retryable.errorCode() == null ? "WALLET_RETRYABLE" : retryable.errorCode();
    Duration age = Duration.between(row.createdAt(), now);
    if (age.compareTo(properties.haltBefore()) >= 0) {
      finishService.finishTerminal(row, errorCode, now, true);
      return;
    }
    finishService.finishRetryable(row, errorCode, retryable.retryAfterSeconds(), now);
  }

  /** Exposed for diagnostics/tests: the bounded retry delay for an attempt count. */
  public Duration retryDelay(int attemptCount, @Nullable Integer retryAfterSeconds) {
    if (retryAfterSeconds != null && retryAfterSeconds > 0) {
      return Duration.ofSeconds(retryAfterSeconds);
    }
    long multiplier = 1L << Math.min(attemptCount, 20);
    Duration delay = properties.retryBaseBackoff().multipliedBy(multiplier);
    return delay.compareTo(properties.retryMaxBackoff()) > 0 ? properties.retryMaxBackoff() : delay;
  }
}
