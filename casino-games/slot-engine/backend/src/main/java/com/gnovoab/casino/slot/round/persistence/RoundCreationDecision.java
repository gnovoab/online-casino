package com.gnovoab.casino.slot.round.persistence;

import com.gnovoab.casino.slot.round.GameRound;

/** Outcome of the short TX1 lookup-before-conflict decision + insert attempt (ADR-SL-04). */
public sealed interface RoundCreationDecision
    permits RoundCreationDecision.Created,
        RoundCreationDecision.Existing,
        RoundCreationDecision.ActiveConflict {

  record Created(GameRound round) implements RoundCreationDecision {}

  record Existing(GameRound round) implements RoundCreationDecision {}

  record ActiveConflict() implements RoundCreationDecision {
    public static final ActiveConflict INSTANCE = new ActiveConflict();
  }
}
