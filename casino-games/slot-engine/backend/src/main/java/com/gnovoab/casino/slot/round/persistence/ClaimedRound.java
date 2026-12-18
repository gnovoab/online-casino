package com.gnovoab.casino.slot.round.persistence;

import com.gnovoab.casino.slot.round.RoundStatus;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Snapshot of one sweeper-claimed {@code game_rounds} row returned by TX-A ({@code FOR UPDATE SKIP
 * LOCKED} selection + lease mint). No HTTP happens inside the claim transaction; the sweeper holds
 * {@code leaseToken} as its sole fencing predicate for every later finish.
 */
public record ClaimedRound(
    UUID roundId,
    UUID playerId,
    String gameId,
    RoundStatus status,
    long coinValueMinorUnits,
    long totalBetMinorUnits,
    @Nullable Long totalWinMinorUnits,
    int attemptCount,
    @Nullable Instant scheduledRetryAt,
    Instant createdAt,
    Instant claimedAt,
    Instant lockedUntil,
    String leaseOwner,
    UUID leaseToken) {

  /** Redacts player identifier and fencing token so diagnostics cannot leak PII/tokens. */
  @Override
  public String toString() {
    return "ClaimedRound[roundId="
        + roundId
        + ", playerId=<redacted>, gameId="
        + gameId
        + ", status="
        + status
        + ", coinValueMinorUnits="
        + coinValueMinorUnits
        + ", totalBetMinorUnits="
        + totalBetMinorUnits
        + ", totalWinMinorUnits="
        + totalWinMinorUnits
        + ", attemptCount="
        + attemptCount
        + ", scheduledRetryAt="
        + scheduledRetryAt
        + ", createdAt="
        + createdAt
        + ", claimedAt="
        + claimedAt
        + ", lockedUntil="
        + lockedUntil
        + ", leaseOwner="
        + leaseOwner
        + ", leaseToken=<redacted>]";
  }
}
