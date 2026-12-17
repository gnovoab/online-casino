/**
 * Round lifecycle module skeleton (WI-SE-008/WI-SE-009).
 *
 * <p>Public API: {@code RoundService}, round DTO records, {@code RoundStatus}. Internal packages:
 * {@code round.saga} (guarded state transitions), {@code round.persistence} (exclusive owner of
 * {@code game_rounds}), and {@code round.sweeper} (multi-replica leased reconciliation driving
 * rounds only through {@code round.saga}). No production types are introduced by the scaffold.
 */
package com.gnovoab.casino.slot.round;
