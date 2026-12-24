package com.gnovoab.virtualsports.football.engine.match.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@DisplayName("Engine match claim isolation, expired-lease reclaim and creation-window boundaries")
class MatchClaimIsolationIntegrationTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");
  private static final Instant CREATION_CUTOFF = NOW.plusSeconds(5400);
  private static final Instant REFRESH_CUTOFF = NOW.minusSeconds(30);
  private static final Instant RESULT_CUTOFF = NOW.minusSeconds(5400);
  private static final UUID LEAGUE_ID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");

  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  private JdbcClient jdbc;
  private MatchRepository repository;

  @BeforeEach
  void setUp() {
    Flyway.configure()
        .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
        .cleanDisabled(false)
        .load()
        .clean();
    Flyway.configure()
        .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
        .load()
        .migrate();
    DriverManagerDataSource dataSource =
        new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    jdbc = JdbcClient.create(dataSource);
    repository = new MatchRepository(jdbc);
    jdbc.sql(
            "INSERT INTO leagues (id, code, name, season, status, created_at)"
                + " VALUES (:id, 'virtual-league-s1', 'Virtual Soccer League — Slice 1', '2026',"
                + " 'ACTIVE', :createdAt)")
        .param("id", LEAGUE_ID)
        .param("createdAt", Timestamp.from(NOW.minusSeconds(86400)))
        .update();
  }

  private void insertMatch(
      String seriesId,
      Instant scheduledKickoff,
      Instant kickoffAt,
      String state,
      Instant updatedAt,
      @Nullable String leaseOwner,
      @Nullable UUID leaseToken,
      @Nullable Instant leaseExpiresAt) {
    jdbc.sql(
            "INSERT INTO matches (series_id, league_id, competition_id, competition_name,"
                + " home_team, away_team, scheduled_kickoff, kickoff_at, state, rng_seed,"
                + " last_sequence_number, lease_owner, lease_token, lease_expires_at,"
                + " created_at, updated_at) VALUES (:seriesId, :leagueId, 'virtual-league-s1',"
                + " 'League', 'Home', 'Away', :scheduledKickoff, :kickoffAt, :state, '7', 0,"
                + " :leaseOwner, :leaseToken, :leaseExpiresAt, :createdAt, :updatedAt)")
        .param("seriesId", seriesId)
        .param("leagueId", LEAGUE_ID)
        .param("scheduledKickoff", Timestamp.from(scheduledKickoff))
        .param("kickoffAt", Timestamp.from(kickoffAt))
        .param("state", state)
        .param("leaseOwner", leaseOwner)
        .param("leaseToken", leaseToken)
        .param("leaseExpiresAt", leaseExpiresAt == null ? null : Timestamp.from(leaseExpiresAt))
        .param("createdAt", Timestamp.from(NOW.minusSeconds(7200)))
        .param("updatedAt", Timestamp.from(updatedAt))
        .update();
  }

  @Test
  @DisplayName(
      "claimDueMatches claims due rows at exact window/lease-expiry boundaries, skips excluded rows"
          + " and replaces expired lease tokens")
  void claimsDueRowsAtExactBoundariesAndSkipsExcludedRows() {
    UUID oldExpiredToken = UUID.randomUUID();
    UUID activeToken = UUID.randomUUID();
    insertMatch("vf-closed-due", RESULT_CUTOFF, RESULT_CUTOFF, "CLOSED", NOW, null, null, null);
    insertMatch("vf-live-due", NOW.minusSeconds(120), NOW, "PRE_MATCH", NOW, null, null, null);
    insertMatch(
        "vf-leased-expired",
        NOW.plusSeconds(1000),
        NOW.plusSeconds(1000),
        "SCHEDULED",
        NOW,
        "old-owner",
        oldExpiredToken,
        NOW);
    insertMatch(
        "vf-due-earlier",
        NOW.plusSeconds(2000),
        NOW.plusSeconds(2000),
        "SCHEDULED",
        NOW,
        null,
        null,
        null);
    insertMatch(
        "vf-refresh-due",
        NOW.plusSeconds(3000),
        NOW.plusSeconds(600),
        "PRE_MATCH",
        REFRESH_CUTOFF,
        null,
        null,
        null);
    insertMatch(
        "vf-due-exact", CREATION_CUTOFF, CREATION_CUTOFF, "SCHEDULED", NOW, null, null, null);
    insertMatch(
        "vf-not-yet",
        CREATION_CUTOFF.plusSeconds(1),
        CREATION_CUTOFF.plusSeconds(1),
        "SCHEDULED",
        NOW,
        null,
        null,
        null);
    insertMatch(
        "vf-refresh-fresh",
        NOW.plusSeconds(4000),
        NOW.plusSeconds(600),
        "PRE_MATCH",
        NOW.minusSeconds(1),
        null,
        null,
        null);
    insertMatch(
        "vf-leased-active",
        NOW.plusSeconds(2500),
        NOW.plusSeconds(2500),
        "SCHEDULED",
        NOW,
        "other",
        activeToken,
        NOW.plusSeconds(120));

    Instant leaseExpiresAt = NOW.plusSeconds(30);
    List<MatchRepository.LeaseClaim> claims =
        repository.claimDueMatches(
            NOW, CREATION_CUTOFF, REFRESH_CUTOFF, RESULT_CUTOFF, 10, "engine-a", leaseExpiresAt);
    assertThat(claims)
        .extracting(MatchRepository.LeaseClaim::seriesId)
        .containsExactlyInAnyOrder(
            "vf-closed-due",
            "vf-live-due",
            "vf-leased-expired",
            "vf-due-earlier",
            "vf-refresh-due",
            "vf-due-exact");
    Set<UUID> tokens = new HashSet<>();
    for (MatchRepository.LeaseClaim claim : claims) {
      assertThat(claim.leaseToken()).isNotNull();
      tokens.add(claim.leaseToken());
      assertThat(claimLease(claim.seriesId()))
          .containsEntry("lease_owner", "engine-a")
          .containsEntry("lease_token", claim.leaseToken())
          .containsEntry("lease_expires_at", Timestamp.from(leaseExpiresAt));
    }
    assertThat(tokens).hasSize(6);
    assertThat(claimLease("vf-leased-expired").get("lease_token")).isNotEqualTo(oldExpiredToken);
    assertThat(claimLease("vf-leased-active"))
        .containsEntry("lease_owner", "other")
        .containsEntry("lease_token", activeToken)
        .containsEntry("lease_expires_at", Timestamp.from(NOW.plusSeconds(120)));
    assertThat(claimLease("vf-not-yet").get("lease_owner")).isNull();
    assertThat(claimLease("vf-refresh-fresh").get("lease_owner")).isNull();

    assertThat(
            repository.claimDueMatches(
                NOW,
                CREATION_CUTOFF,
                REFRESH_CUTOFF,
                RESULT_CUTOFF,
                10,
                "engine-idle",
                leaseExpiresAt))
        .isEmpty();

    // At the exact lease-expiry boundary the rows become claimable again with fresh tokens.
    Instant nextNow = NOW.plusSeconds(30);
    List<MatchRepository.LeaseClaim> reclaimed =
        repository.claimDueMatches(
            nextNow,
            CREATION_CUTOFF,
            REFRESH_CUTOFF,
            RESULT_CUTOFF,
            10,
            "engine-b",
            nextNow.plusSeconds(30));
    assertThat(reclaimed)
        .extracting(MatchRepository.LeaseClaim::seriesId)
        .containsExactlyInAnyOrder(
            "vf-closed-due",
            "vf-live-due",
            "vf-leased-expired",
            "vf-due-earlier",
            "vf-refresh-due",
            "vf-due-exact");
    for (MatchRepository.LeaseClaim claim : reclaimed) {
      assertThat(tokens).doesNotContain(claim.leaseToken());
      assertThat(claimLease(claim.seriesId()))
          .containsEntry("lease_owner", "engine-b")
          .containsEntry("lease_token", claim.leaseToken());
    }
  }

  @Test
  @DisplayName("creation lead window includes exact cutoff and excludes cutoff + 1s")
  void creationLeadWindowIsInclusiveAtExactCutoffAndExcludesOneSecondAfter() {
    insertMatch(
        "vf-window-exact", CREATION_CUTOFF, CREATION_CUTOFF, "SCHEDULED", NOW, null, null, null);
    insertMatch(
        "vf-window-after",
        CREATION_CUTOFF.plusSeconds(1),
        CREATION_CUTOFF.plusSeconds(1),
        "SCHEDULED",
        NOW,
        null,
        null,
        null);

    List<MatchRepository.LeaseClaim> first =
        repository.claimDueMatches(
            NOW,
            CREATION_CUTOFF,
            REFRESH_CUTOFF,
            RESULT_CUTOFF,
            10,
            "engine-a",
            NOW.plusSeconds(30));
    assertThat(first)
        .extracting(MatchRepository.LeaseClaim::seriesId)
        .containsExactly("vf-window-exact");

    Instant nextNow = NOW.plusSeconds(1);
    List<MatchRepository.LeaseClaim> second =
        repository.claimDueMatches(
            nextNow,
            CREATION_CUTOFF.plusSeconds(1),
            REFRESH_CUTOFF,
            RESULT_CUTOFF,
            10,
            "engine-b",
            nextNow.plusSeconds(30));
    assertThat(second)
        .extracting(MatchRepository.LeaseClaim::seriesId)
        .containsExactly("vf-window-after");
  }

  @Test
  @DisplayName("claim batch is capped at the limit and takes the earliest scheduled kickoffs first")
  void claimBatchTakesEarliestScheduledKickoffsFirstUpToTheLimit() {
    // Insertion, series-id and kickoff_at order all run opposite to scheduled_kickoff order.
    for (String[] match : new String[][] {{"vf-a", "300"}, {"vf-b", "200"}, {"vf-c", "100"}}) {
      long offset = Long.parseLong(match[1]);
      insertMatch(
          match[0],
          NOW.plusSeconds(offset),
          NOW.plusSeconds(400 - offset),
          "SCHEDULED",
          NOW,
          null,
          null,
          null);
    }

    List<MatchRepository.LeaseClaim> claims =
        repository.claimDueMatches(
            NOW,
            CREATION_CUTOFF,
            REFRESH_CUTOFF,
            RESULT_CUTOFF,
            2,
            "engine-a",
            NOW.plusSeconds(30));

    assertThat(claims)
        .extracting(MatchRepository.LeaseClaim::seriesId)
        .containsExactlyInAnyOrder("vf-b", "vf-c");
    assertThat(claimLease("vf-a").get("lease_owner")).isNull();
  }

  @Test
  @DisplayName("concurrent claims across many due matches never claim the same row twice")
  void concurrentClaimsAcrossManyDueMatchesNeverDoubleClaim() throws Exception {
    for (int i = 1; i <= 8; i++) {
      Instant kickoff = NOW.plusSeconds(100L * i);
      insertMatch("vf-race-" + i, kickoff, kickoff, "SCHEDULED", NOW, null, null, null);
    }
    ExecutorService pool = Executors.newFixedThreadPool(2);
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<List<MatchRepository.LeaseClaim>>> futures = new ArrayList<>();
      for (String owner : List.of("engine-1", "engine-2")) {
        futures.add(
            pool.submit(() -> {
              ready.countDown();
              if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("start latch timed out");
              }
              return repository.claimDueMatches(
                  NOW,
                  CREATION_CUTOFF,
                  REFRESH_CUTOFF,
                  RESULT_CUTOFF,
                  10,
                  owner,
                  NOW.plusSeconds(30));
            }));
      }
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      List<MatchRepository.LeaseClaim> all = new ArrayList<>();
      for (Future<List<MatchRepository.LeaseClaim>> future : futures) {
        all.addAll(future.get(10, TimeUnit.SECONDS));
      }
      assertThat(all).hasSize(8);
      assertThat(all).extracting(MatchRepository.LeaseClaim::seriesId).doesNotHaveDuplicates();
      assertThat(all).extracting(MatchRepository.LeaseClaim::leaseToken).doesNotHaveDuplicates();
      for (MatchRepository.LeaseClaim claim : all) {
        assertThat(claimLease(claim.seriesId())).containsEntry("lease_token", claim.leaseToken());
      }
    } finally {
      pool.shutdownNow();
    }
  }

  private java.util.Map<String, Object> claimLease(String seriesId) {
    return jdbc.sql(
            "SELECT lease_owner, lease_token, lease_expires_at FROM matches"
                + " WHERE series_id = :seriesId")
        .param("seriesId", seriesId)
        .query((rs, rowNum) -> {
          java.util.Map<String, Object> values = new java.util.HashMap<>();
          values.put("lease_owner", rs.getString("lease_owner"));
          values.put("lease_token", rs.getObject("lease_token", UUID.class));
          values.put("lease_expires_at", rs.getTimestamp("lease_expires_at"));
          return values;
        })
        .single();
  }
}
