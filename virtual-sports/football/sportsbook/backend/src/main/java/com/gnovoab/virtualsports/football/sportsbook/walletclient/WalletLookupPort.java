package com.gnovoab.virtualsports.football.sportsbook.walletclient;

import java.util.UUID;

/** Port for read-only ADR-006 ledger-entries lookup (no Idempotency-Key, no POST /wagers). */
public interface WalletLookupPort {

  LookupOutcome lookupWager(UUID playerId, UUID betId, WalletCallContext context);
}
