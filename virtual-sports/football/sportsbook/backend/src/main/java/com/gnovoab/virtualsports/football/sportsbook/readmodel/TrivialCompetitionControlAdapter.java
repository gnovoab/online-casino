package com.gnovoab.virtualsports.football.sportsbook.readmodel;

import org.springframework.stereotype.Component;

/** Slice 1 adapter: no control plane exists yet, so every competition is trivially ACTIVE. */
@Component
public class TrivialCompetitionControlAdapter implements CompetitionControlPort {

  @Override
  public CompetitionControlState controlState(String competitionId) {
    return CompetitionControlState.ACTIVE;
  }
}
