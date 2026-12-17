package com.gnovoab.virtualsports.football.engine.shared;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Small helpers for PostgreSQL transaction-scoped advisory locks and timestamp mapping. */
public final class PostgresAdvisoryLocks {

  private PostgresAdvisoryLocks() {}

  public static void acquireXactLock(JdbcClient jdbcClient, long key) {
    jdbcClient
        .sql("SELECT pg_advisory_xact_lock(:key)")
        .param("key", key)
        .query((rs, rowNum) -> Boolean.TRUE)
        .list();
  }
}
