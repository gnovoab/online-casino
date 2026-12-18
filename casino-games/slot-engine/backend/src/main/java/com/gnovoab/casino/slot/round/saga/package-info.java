/**
 * Shared guarded round-transition seam (WI-SE-009). {@code RoundSaga} owns single-commit RNG
 * orchestration and status+lease-token fenced finishes used by {@code RoundService} and, from Slice
 * 3, the sweeper. It performs no wallet HTTP and no transaction spans a remote call.
 */
package com.gnovoab.casino.slot.round.saga;
