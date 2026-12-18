/**
 * Multi-replica leased reconciliation sweeper (WI-SE-009, architecture §10). Claims due {@code
 * WAGER_UNKNOWN}/{@code PAYOUT_PENDING} rows and stale {@code INITIATED} rows through {@code
 * RoundPersistence}, performs read-only wager lookup or same-key payout retry outside any
 * transaction, and finishes every transition through the shared {@code round.saga} guarded methods.
 */
package com.gnovoab.casino.slot.round.sweeper;
