package com.gnovoab.virtualsports.football.sportsbook.bet.placement;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetRow;
import java.util.UUID;

/** Result of the Phase 1 short pre-check/insert transaction. */
public sealed interface PreCheckResult permits PreCheckResult.Created, PreCheckResult.Existing {

  record Created(BetRow bet, UUID placementToken) implements PreCheckResult {}

  record Existing(BetRow bet) implements PreCheckResult {}
}
