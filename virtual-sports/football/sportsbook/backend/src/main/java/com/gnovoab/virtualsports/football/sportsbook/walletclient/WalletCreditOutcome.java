package com.gnovoab.virtualsports.football.sportsbook.walletclient;

import java.math.BigDecimal;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Typed outcome of an async payout/refund wallet call (single attempt per dispatcher lease). */
public sealed interface WalletCreditOutcome
    permits WalletCreditOutcome.Succeeded,
        WalletCreditOutcome.Retryable,
        WalletCreditOutcome.Rejected {

  /** 200 OK with verified response receipt. */
  record Succeeded(UUID transactionId, BigDecimal balanceAfter) implements WalletCreditOutcome {}

  /** Retryable/ambiguous transient failure; replay the same deterministic idempotency key. */
  record Retryable(@Nullable String errorCode, @Nullable Integer retryAfterSeconds)
      implements WalletCreditOutcome {}

  /** Non-retryable contract/business failure (4xx). */
  record Rejected(int httpStatus, String errorCode) implements WalletCreditOutcome {}
}
