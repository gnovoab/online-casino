/**
 * Outbound casino wallet client module skeleton (WI-SE-009).
 *
 * <p>Public API: {@code WalletPort} ({@code wager}, {@code payout}, {@code lookupWager}) returning
 * typed outcomes. Internal {@code walletclient.http} holds the RestClient, per-service Service JWT
 * minter, and the separate {@code wallet-wager}/{@code wallet-payout}/{@code wallet-lookup}
 * Resilience4j configuration (ADR-SL-07). No production types are introduced by the scaffold.
 */
package com.gnovoab.casino.slot.walletclient;
