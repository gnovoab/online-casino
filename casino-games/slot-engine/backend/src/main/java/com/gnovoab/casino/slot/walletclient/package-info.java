/**
 * Outbound casino wallet client module (WI-SE-009).
 *
 * <p>Public API: {@code WalletPort} ({@code wager}, {@code payout}, {@code lookupWager}) returning
 * typed outcomes. Internal {@code walletclient.http} holds the HTTP adapter, per-service Service
 * JWT minter, and separate {@code wallet-wager}/{@code wallet-payout}/{@code wallet-lookup}
 * Resilience4j configuration (ADR-SL-07).
 */
package com.gnovoab.casino.slot.walletclient;
