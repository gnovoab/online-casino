package com.gnovoab.virtualsports.football.engine.match;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Engine TeamCatalog")
class TeamCatalogTest {

  @Test
  @DisplayName("picks distinct home and away teams deterministically for a seriesId")
  void picksDistinctTeamsDeterministically() {
    TeamCatalog.Teams first = TeamCatalog.pick("vf-20261217-010");
    TeamCatalog.Teams second = TeamCatalog.pick("vf-20261217-010");
    TeamCatalog.Teams other = TeamCatalog.pick("vf-20261217-011");

    assertThat(first).isEqualTo(second);
    assertThat(first.homeTeam()).isEqualTo("Oakridge Albion");
    assertThat(first.awayTeam()).isEqualTo("Eastgate United");
    assertThat(first.homeTeam()).isNotBlank().isNotEqualTo(first.awayTeam());
    assertThat(other.homeTeam()).isNotBlank();
  }
}
