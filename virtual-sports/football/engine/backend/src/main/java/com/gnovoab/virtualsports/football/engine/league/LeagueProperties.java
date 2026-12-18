package com.gnovoab.virtualsports.football.engine.league;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Single active Slice 1 league definition (`engine.league.*`). */
@ConfigurationProperties("engine.league")
public record LeagueProperties(
    @DefaultValue("virtual-league-s1") String code,
    @DefaultValue("Virtual Soccer League — Slice 1") String name,
    @DefaultValue("2026") String season) {

  public LeagueProperties {
    if (code == null || !code.matches("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")) {
      throw new IllegalArgumentException("engine.league.code is invalid");
    }
    if (name == null || name.isBlank() || name.length() > 128) {
      throw new IllegalArgumentException("engine.league.name is invalid");
    }
    if (season == null || season.isBlank() || season.length() > 64) {
      throw new IllegalArgumentException("engine.league.season is invalid");
    }
  }
}
