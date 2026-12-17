package com.gnovoab.virtualsports.football.sportsbook.bet.placement;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;

/** Status resulting from the Phase 3 finalize barrier transaction. */
public record FinalizeStatus(BetStatus status) {}
