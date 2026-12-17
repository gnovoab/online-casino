package com.gnovoab.virtualsports.football.engine.match;

import com.gnovoab.virtualsports.football.engine.simulation.SeedDerivation;
import java.util.List;

/** Operator-agnostic virtual team pool with deterministic fixture selection (no PII). */
public final class TeamCatalog {

  private static final List<String> TEAMS =
      List.of(
          "Northbridge FC",
          "Riverside Athletic",
          "Harbour City",
          "Eastgate United",
          "Kingsway Rovers",
          "Westfield Town",
          "Oakridge Albion",
          "Stonebridge Wanderers");

  private TeamCatalog() {}

  public record Teams(String homeTeam, String awayTeam) {}

  public static Teams pick(String seriesId) {
    int homeIndex = Math.floorMod(SeedDerivation.deriveLong("home-team", seriesId), TEAMS.size());
    int offset =
        1 + Math.floorMod(SeedDerivation.deriveLong("away-team", seriesId), TEAMS.size() - 1);
    int awayIndex = (homeIndex + offset) % TEAMS.size();
    return new Teams(TEAMS.get(homeIndex), TEAMS.get(awayIndex));
  }
}
