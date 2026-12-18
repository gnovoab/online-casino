package com.gnovoab.casino.slot.round.sweeper;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;

/** Test-only fixture proving direct SQL from the sweeper package is rejected. */
public final class SweeperSqlFixture {
  @Nullable private JdbcTemplate jdbcTemplate;
}
