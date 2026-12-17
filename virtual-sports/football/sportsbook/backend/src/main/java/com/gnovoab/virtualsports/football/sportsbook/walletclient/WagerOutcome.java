package com.gnovoab.virtualsports.football.sportsbook.walletclient;

import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import java.math.BigDecimal;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Typed outcome of the synchronous ADR-006 WAGER call. */
public sealed interface WagerOutcome
    permits WagerOutcome.Confirmed, WagerOutcome.Rejected, WagerOutcome.Ambiguous {

  /** Confirmed debit (200 OK with parseable receipt). */
  record Confirmed(UUID transactionId, BigDecimal balanceAfter) implements WagerOutcome {}

  /** Verified terminal pre-commit rejection; no debit occurred. */
  record Rejected(String failureCode, int httpStatus, SportsbookErrorCode errorCode)
      implements WagerOutcome {}

  /** Ambiguous outcome (timeout/transport/unverified transient); sticky WAGER_UNKNOWN. */
  record Ambiguous(@Nullable String lastErrorCode) implements WagerOutcome {}
}
