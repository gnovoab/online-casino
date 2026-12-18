package com.gnovoab.casino.slot.walletclient;

import java.util.UUID;

/** Read-only reconciliation lookup for a settled {@code WAGER} ledger entry. */
public record WagerLookupCommand(
    UUID roundId, UUID playerId, String gameId, long expectedAmountMinorUnits) {}
