package com.gnovoab.virtualsports.football.engine.match.persistence;

import static com.gnovoab.virtualsports.football.engine.testsupport.JdbcMocks.invokeMapper;
import static com.gnovoab.virtualsports.football.engine.testsupport.JdbcMocks.jdbcClient;
import static com.gnovoab.virtualsports.football.engine.testsupport.JdbcMocks.statementSpec;
import static com.gnovoab.virtualsports.football.engine.testsupport.JdbcMocks.stubRowMapperQuery;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.engine.match.Match;
import com.gnovoab.virtualsports.football.engine.match.MatchState;
import com.gnovoab.virtualsports.football.engine.outbox.LeaseLostException;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;

@DisplayName("MatchRepository — guarded SQL, lease fencing, mapping, and claim query")
class MatchRepositoryTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");
  private static final String SERIES = "vf-20261217-010";
  private static final UUID LEAGUE = UUID.randomUUID();
  private static final UUID TOKEN = UUID.randomUUID();

  private static OffsetDateTime db(Instant instant) {
    return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  @Test
  @DisplayName("existsByLeagueAndKickoff reflects count > 0")
  void existsByLeagueAndKickoff() {
    StatementSpec statement = statementSpec();
    JdbcClient.MappedQuerySpec<Long> longSpec = mock(JdbcClient.MappedQuerySpec.class);
    when(statement.query(Long.class)).thenReturn(longSpec);
    MatchRepository repository = new MatchRepository(jdbcClient(statement));

    when(longSpec.single()).thenReturn(0L);
    assertThat(repository.existsByLeagueAndKickoff(LEAGUE, NOW)).isFalse();
    when(longSpec.single()).thenReturn(1L);
    assertThat(repository.existsByLeagueAndKickoff(LEAGUE, NOW)).isTrue();
  }

  @Test
  @DisplayName("findBySeriesId maps all columns including nullable lease columns")
  void findBySeriesIdMapsMatch() throws Exception {
    StatementSpec statement = statementSpec();
    Match match = sampleMatch(false);
    ArgumentCaptor<RowMapper<Match>> captor = stubRowMapperQuery(statement, List.of(match));
    ResultSet rs = mock(ResultSet.class);
    stubMatchResultSet(rs, false);
    MatchRepository repository = new MatchRepository(jdbcClient(statement));

    assertThat(repository.findBySeriesId(SERIES)).contains(match);
    assertThat(invokeMapper(captor, rs)).isEqualTo(match);

    Match leased = sampleMatch(true);
    stubMatchResultSet(rs, true);
    assertThat(invokeMapper(captor, rs)).isEqualTo(leased);
  }

  private static Match sampleMatch(boolean leased) {
    return new Match(
        SERIES,
        LEAGUE,
        "virtual-league-s1",
        "Virtual Soccer League — Slice 1",
        "Northbridge FC",
        "Riverside Athletic",
        NOW,
        NOW.plusSeconds(5400),
        MatchState.PRE_MATCH,
        "42",
        2L,
        leased ? "engine-local" : null,
        leased ? TOKEN : null,
        leased ? NOW.plusSeconds(30) : null,
        NOW,
        NOW);
  }

  private static void stubMatchResultSet(ResultSet rs, boolean leased) throws Exception {
    when(rs.getString("series_id")).thenReturn(SERIES);
    when(rs.getString("league_id")).thenReturn(LEAGUE.toString());
    when(rs.getString("competition_id")).thenReturn("virtual-league-s1");
    when(rs.getString("competition_name")).thenReturn("Virtual Soccer League — Slice 1");
    when(rs.getString("home_team")).thenReturn("Northbridge FC");
    when(rs.getString("away_team")).thenReturn("Riverside Athletic");
    when(rs.getObject("scheduled_kickoff", OffsetDateTime.class)).thenReturn(db(NOW));
    when(rs.getObject("kickoff_at", OffsetDateTime.class)).thenReturn(db(NOW.plusSeconds(5400)));
    when(rs.getString("state")).thenReturn("PRE_MATCH");
    when(rs.getString("rng_seed")).thenReturn("42");
    when(rs.getLong("last_sequence_number")).thenReturn(2L);
    when(rs.getString("lease_owner")).thenReturn(leased ? "engine-local" : null);
    when(rs.getString("lease_token")).thenReturn(leased ? TOKEN.toString() : null);
    when(rs.getObject("lease_expires_at", OffsetDateTime.class))
        .thenReturn(leased ? db(NOW.plusSeconds(30)) : null);
    when(rs.getObject("created_at", OffsetDateTime.class)).thenReturn(db(NOW));
    when(rs.getObject("updated_at", OffsetDateTime.class)).thenReturn(db(NOW));
  }

  @Test
  @DisplayName("insert binds nullable and non-null lease columns distinctly")
  void insertBindsLeaseColumns() {
    StatementSpec statement = statementSpec();
    MatchRepository repository = new MatchRepository(jdbcClient(statement));
    Match leased = sampleMatch(true);

    repository.insert(leased);

    verify(statement).param("leaseToken", TOKEN.toString());
    verify(statement).param("leaseOwner", "engine-local");
    verify(statement).param("leaseExpiresAt", db(NOW.plusSeconds(30)));
    verify(statement).update();

    Match unleased = sampleMatch(false);
    repository.insert(unleased);
    verify(statement).param("leaseOwner", null);
    verify(statement).param("leaseToken", null);
    verify(statement).param("leaseExpiresAt", null);
  }

  @Test
  @DisplayName("fenceRow and transitionState require exactly one updated row")
  void guardedTransitionsRequireOneRow() {
    StatementSpec statement = statementSpec();
    MatchRepository repository = new MatchRepository(jdbcClient(statement));
    when(statement.update()).thenReturn(1, 0, 1, 0);

    repository.fenceRow(SERIES, TOKEN, NOW);
    assertThatThrownBy(() -> repository.fenceRow(SERIES, TOKEN, NOW))
        .isInstanceOf(LeaseLostException.class);
    repository.transitionState(SERIES, TOKEN, MatchState.SCHEDULED, MatchState.PRE_MATCH, NOW);
    assertThatThrownBy(() ->
            repository.transitionState(
                SERIES, TOKEN, MatchState.SCHEDULED, MatchState.PRE_MATCH, NOW))
        .isInstanceOf(LeaseLostException.class);
  }

  @Test
  @DisplayName("renewLease and releaseLease return true only on single-row update")
  void renewAndReleaseOutcomes() {
    StatementSpec statement = statementSpec();
    MatchRepository repository = new MatchRepository(jdbcClient(statement));
    when(statement.update()).thenReturn(1, 0, 1, 0);

    assertThat(repository.renewLease(SERIES, TOKEN, NOW, NOW.plusSeconds(30))).isTrue();
    assertThat(repository.renewLease(SERIES, TOKEN, NOW, NOW.plusSeconds(30))).isFalse();
    assertThat(repository.releaseLease(SERIES, TOKEN)).isTrue();
    assertThat(repository.releaseLease(SERIES, TOKEN)).isFalse();
  }

  @Test
  @DisplayName("claimDueMatches returns mapped lease claims with fresh tokens")
  void claimDueMatches() throws Exception {
    StatementSpec statement = statementSpec();
    UUID token = UUID.randomUUID();
    MatchRepository.LeaseClaim claim = new MatchRepository.LeaseClaim(SERIES, token);
    ArgumentCaptor<RowMapper<MatchRepository.LeaseClaim>> captor =
        stubRowMapperQuery(statement, List.of(claim));
    ResultSet rs = mock(ResultSet.class);
    when(rs.getString("series_id")).thenReturn(SERIES);
    when(rs.getString("lease_token")).thenReturn(token.toString());
    JdbcClient jdbc = jdbcClient(statement);
    MatchRepository repository = new MatchRepository(jdbc);

    List<MatchRepository.LeaseClaim> claims =
        repository.claimDueMatches(
            NOW,
            NOW.plusSeconds(5400),
            NOW.minusSeconds(30),
            NOW.minusSeconds(5400),
            10,
            "engine-local",
            NOW.plusSeconds(30));

    assertThat(claims).containsExactly(claim);
    assertThat(invokeMapper(captor, rs)).isEqualTo(claim);
    verify(statement).param(eq("limit"), eq(10));
    verify(statement).param("creationCutoff", db(NOW.plusSeconds(5400)));
    verify(jdbc).sql(org.mockito.ArgumentMatchers.contains("scheduled_kickoff <= :creationCutoff"));
  }

  @Test
  @DisplayName("findBySeriesId SQL uses the expected statement shape")
  void usesGuardedSql() {
    StatementSpec statement = statementSpec();
    stubRowMapperQuery(statement, List.of());
    JdbcClient jdbc = jdbcClient(statement);
    MatchRepository repository = new MatchRepository(jdbc);

    repository.findBySeriesId(SERIES);
    verify(jdbc).sql(org.mockito.ArgumentMatchers.contains("FROM matches"));
    verify(statement).param("seriesId", SERIES);
    verify(statement, org.mockito.Mockito.atLeastOnce())
        .param(anyString(), org.mockito.ArgumentMatchers.any());
  }
}
