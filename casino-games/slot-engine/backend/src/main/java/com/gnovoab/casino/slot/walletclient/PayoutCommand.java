package com.gnovoab.casino.slot.walletclient;

import java.util.UUID;

/** One deterministic casino {@code PAYOUT} command (minor units; key {@code payout:{roundId}}). */
public record PayoutCommand(
    UUID roundId, UUID playerId, String gameId, long amountMinorUnits, String idempotencyKey) {}
