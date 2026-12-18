package com.gnovoab.casino.slot.walletclient;

import java.util.UUID;

/** One deterministic casino {@code WAGER} command (minor units; key {@code wager:{roundId}}). */
public record WagerCommand(
    UUID roundId, UUID playerId, String gameId, long amountMinorUnits, String idempotencyKey) {}
