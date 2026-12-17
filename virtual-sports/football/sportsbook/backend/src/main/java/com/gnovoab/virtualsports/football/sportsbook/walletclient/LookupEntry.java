package com.gnovoab.virtualsports.football.sportsbook.walletclient;

import java.math.BigDecimal;
import java.util.UUID;

/** Verified read-only WAGER ledger entry returned by the lookup endpoint. */
public record LookupEntry(
    UUID transactionId,
    String type,
    BigDecimal amount,
    BigDecimal balanceAfter,
    String gameId,
    String externalReferenceId) {}
