package com.gnovoab.casino.slot.shared;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Set;

/** Bounded-cardinality Micrometer metrics for auth/JWKS and round outcomes (no PII tags). */
public final class SlotMetrics {

  public static final String JWKS_COUNTER = "slot.jwks.requests";
  public static final String ROUND_OUTCOMES_COUNTER = "slot.rounds.outcomes";
  public static final String RATE_LIMIT_REJECTED_COUNTER = "slot.rate_limit.rejected";
  public static final String WALLET_OUTCOMES_COUNTER = "slot.wallet.outcomes";
  public static final String SWEEPER_STUCK_COUNTER = "slot.sweeper.stuck_over_1h";
  public static final String SWEEPER_RECONCILIATION_COUNTER =
      "slot.sweeper.reconciliation_required";
  public static final String SWEEPER_OUTCOMES_COUNTER = "slot.sweeper.outcomes";

  private static final Set<String> WALLET_OPERATIONS = Set.of("wager", "payout", "lookup");
  private static final Set<String> WALLET_OUTCOMES =
      Set.of("success", "replayed", "nonretryable", "transient", "ambiguous", "circuit_open");
  private static final Set<String> SWEEPER_OUTCOMES =
      Set.of(
          "settled",
          "payout_pending",
          "wager_unknown",
          "failed",
          "reconciliation_required",
          "lease_lost");

  private static final Set<String> KNOWN_STATUSES =
      Set.of(
          "INITIATED",
          "WAGER_UNKNOWN",
          "PAYOUT_PENDING",
          "SETTLED",
          "FAILED",
          "RECONCILIATION_REQUIRED",
          "VALIDATION_ERROR",
          "UNAUTHORIZED",
          "SELF_EXCLUDED",
          "GAME_NOT_FOUND",
          "ROUND_NOT_FOUND",
          "IDEMPOTENCY_KEY_CONFLICT",
          "ROUND_IN_PROGRESS",
          "ACTIVE_ROUND_IN_PROGRESS",
          "INSUFFICIENT_FUNDS",
          "RATE_LIMIT_EXCEEDED",
          "WAGER_NOT_COMMITTED",
          "SERVICE_UNAVAILABLE");

  private final MeterRegistry meterRegistry;

  public SlotMetrics(MeterRegistry meterRegistry) {
    this.meterRegistry = meterRegistry;
  }

  public void recordJwksOutcome(String outcome) {
    Counter.builder(JWKS_COUNTER)
        .description("Player JWKS auth outcomes")
        .tag("outcome", outcome)
        .register(meterRegistry)
        .increment();
  }

  public void recordRoundOutcome(String gameId, String status) {
    String safeGameId = gameId.isBlank() ? "invalid" : gameId;
    String safeStatus = KNOWN_STATUSES.contains(status) ? status : "UNKNOWN";
    Counter.builder(ROUND_OUTCOMES_COUNTER)
        .description("Slot round request outcomes")
        .tag("game_id", safeGameId)
        .tag("status", safeStatus)
        .register(meterRegistry)
        .increment();
  }

  public void recordRateLimitRejected() {
    Counter.builder(RATE_LIMIT_REJECTED_COUNTER)
        .description("POST /rounds requests rejected by the per-player rate limiter")
        .register(meterRegistry)
        .increment();
  }

  public void recordWalletOutcome(String operation, String outcome) {
    if (!WALLET_OPERATIONS.contains(operation) || !WALLET_OUTCOMES.contains(outcome)) {
      return;
    }
    Counter.builder(WALLET_OUTCOMES_COUNTER)
        .description("Slot wallet client outcomes")
        .tag("operation", operation)
        .tag("outcome", outcome)
        .register(meterRegistry)
        .increment();
  }

  public void recordSweeperStuck() {
    Counter.builder(SWEEPER_STUCK_COUNTER)
        .description("Sweeper rounds unresolved for more than one hour")
        .register(meterRegistry)
        .increment();
  }

  public void recordSweeperReconciliationRequired() {
    Counter.builder(SWEEPER_RECONCILIATION_COUNTER)
        .description("Sweeper rounds halted to RECONCILIATION_REQUIRED")
        .register(meterRegistry)
        .increment();
  }

  public void recordSweeperOutcome(String outcome) {
    if (!SWEEPER_OUTCOMES.contains(outcome)) {
      return;
    }
    Counter.builder(SWEEPER_OUTCOMES_COUNTER)
        .description("Sweeper reconciliation finish outcomes")
        .tag("outcome", outcome)
        .register(meterRegistry)
        .increment();
  }
}
