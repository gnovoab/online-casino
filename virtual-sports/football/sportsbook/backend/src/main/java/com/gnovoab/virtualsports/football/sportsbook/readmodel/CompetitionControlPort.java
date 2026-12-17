package com.gnovoab.virtualsports.football.sportsbook.readmodel;

/** Pre-HTTP competition control check port (A1). */
public interface CompetitionControlPort {

  CompetitionControlState controlState(String competitionId);
}
