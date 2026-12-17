package com.gnovoab.virtualsports.football.engine.league;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.engine.league.persistence.LeagueRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.simple.JdbcClient;

@DisplayName("LeagueService — single active league with advisory lock race safety")
class LeagueServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");

  @Test
  @DisplayName("returns the existing active league while holding the transaction advisory lock")
  void returnsExistingActiveLeague() {
    LeagueRepository repository = mock(LeagueRepository.class);
    JdbcClient jdbcClient = mock(JdbcClient.class, org.mockito.Answers.RETURNS_DEEP_STUBS);
    League league =
        new League(
            UUID.randomUUID(),
            "virtual-league-s1",
            "Virtual Soccer League — Slice 1",
            "2026",
            "ACTIVE",
            NOW);
    when(repository.findActive()).thenReturn(Optional.of(league));
    LeagueService service =
        new LeagueService(
            repository,
            new LeagueProperties("virtual-league-s1", "Virtual Soccer League — Slice 1", "2026"),
            jdbcClient);

    League result = service.ensureActiveLeague(NOW);

    assertThat(result).isEqualTo(league);
    verify(jdbcClient).sql(contains("pg_advisory_xact_lock"));
    verify(repository, never()).insertIfAbsent(any());
  }

  @Test
  @DisplayName("inserts and returns the deterministic active league when none exists")
  void createsLeagueWhenAbsent() {
    LeagueRepository repository = mock(LeagueRepository.class);
    JdbcClient jdbcClient = mock(JdbcClient.class, org.mockito.Answers.RETURNS_DEEP_STUBS);
    LeagueProperties properties =
        new LeagueProperties("virtual-league-s1", "Virtual Soccer League — Slice 1", "2026");
    League expected =
        new League(
            UUID.nameUUIDFromBytes(
                "league:virtual-league-s1".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
            "virtual-league-s1",
            "Virtual Soccer League — Slice 1",
            "2026",
            "ACTIVE",
            NOW);
    when(repository.findActive()).thenReturn(Optional.empty(), Optional.of(expected));
    LeagueService service = new LeagueService(repository, properties, jdbcClient);

    League result = service.ensureActiveLeague(NOW);

    assertThat(result).isEqualTo(expected);
    ArgumentCaptor<League> inserted = ArgumentCaptor.forClass(League.class);
    verify(repository).insertIfAbsent(inserted.capture());
    assertThat(inserted.getValue()).isEqualTo(expected);
  }

  @Test
  @DisplayName("fails loudly if the active league still cannot be read after insert")
  void failsWhenLeagueStillMissing() {
    LeagueRepository repository = mock(LeagueRepository.class);
    JdbcClient jdbcClient = mock(JdbcClient.class, org.mockito.Answers.RETURNS_DEEP_STUBS);
    when(repository.findActive()).thenReturn(Optional.empty());
    LeagueService service =
        new LeagueService(
            repository,
            new LeagueProperties("virtual-league-s1", "Virtual Soccer League — Slice 1", "2026"),
            jdbcClient);

    assertThatThrownBy(() -> service.ensureActiveLeague(NOW))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Active league");
  }
}
