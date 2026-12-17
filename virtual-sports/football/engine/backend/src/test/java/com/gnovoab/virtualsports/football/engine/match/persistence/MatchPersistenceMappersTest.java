package com.gnovoab.virtualsports.football.engine.match.persistence;

import static com.gnovoab.virtualsports.football.engine.testsupport.JdbcMocks.invokeMapper;
import static com.gnovoab.virtualsports.football.engine.testsupport.JdbcMocks.jdbcClient;
import static com.gnovoab.virtualsports.football.engine.testsupport.JdbcMocks.statementSpec;
import static com.gnovoab.virtualsports.football.engine.testsupport.JdbcMocks.stubRowMapperQuery;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.engine.match.MarketStatus;
import com.gnovoab.virtualsports.football.engine.match.SelectionResultValue;
import java.math.BigDecimal;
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
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;

@DisplayName("SelectionResult/Market/Selection/League repositories — row mapping and insert-once")
class MatchPersistenceMappersTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");
  private static final String SERIES = "vf-20261217-010";

  private static OffsetDateTime db(Instant instant) {
    return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  @Test
  @DisplayName("SelectionResultRepository maps results and insertOnce returns true only on insert")
  void selectionResultRepository() throws Exception {
    StatementSpec statement = statementSpec();
    UUID selectionId = UUID.randomUUID();
    UUID messageId = UUID.randomUUID();
    SelectionResultRepository.StoredSelectionResult expected =
        new SelectionResultRepository.StoredSelectionResult(
            selectionId, SelectionResultValue.WON, false, NOW, 4L, messageId);
    ArgumentCaptor<RowMapper<SelectionResultRepository.StoredSelectionResult>> captor =
        stubRowMapperQuery(statement, List.of(expected));
    when(statement.update()).thenReturn(1, 0);
    SelectionResultRepository repository = new SelectionResultRepository(jdbcClient(statement));

    assertThat(repository.findBySeriesId(SERIES)).containsExactly(expected);
    ResultSet rs = mock(ResultSet.class);
    when(rs.getString("selection_id")).thenReturn(selectionId.toString());
    when(rs.getString("result")).thenReturn("WON");
    when(rs.getBoolean("partial")).thenReturn(false);
    when(rs.getObject("recorded_at", OffsetDateTime.class)).thenReturn(db(NOW));
    when(rs.getLong("sequence_number")).thenReturn(4L);
    when(rs.getString("message_id")).thenReturn(messageId.toString());
    assertThat(invokeMapper(captor, rs)).isEqualTo(expected);

    assertThat(
            repository.insertOnce(selectionId, SelectionResultValue.WON, false, NOW, 4L, messageId))
        .isTrue();
    assertThat(
            repository.insertOnce(selectionId, SelectionResultValue.WON, false, NOW, 4L, messageId))
        .isFalse();
  }

  @Test
  @DisplayName("MarketRepository maps stored markets and handles absent rows")
  void marketRepository() throws Exception {
    StatementSpec statement = statementSpec();
    UUID marketId = UUID.randomUUID();
    MarketRepository.StoredMarket expected =
        new MarketRepository.StoredMarket(
            marketId, SERIES, "1X2", "Match Result (1X2)", MarketStatus.OPEN, 1);
    ArgumentCaptor<RowMapper<MarketRepository.StoredMarket>> captor =
        stubRowMapperQuery(statement, List.of(expected));
    MarketRepository repository = new MarketRepository(jdbcClient(statement));

    assertThat(repository.findBySeriesId(SERIES)).contains(expected);
    ResultSet rs = mock(ResultSet.class);
    when(rs.getString("id")).thenReturn(marketId.toString());
    when(rs.getString("series_id")).thenReturn(SERIES);
    when(rs.getString("market_code")).thenReturn("1X2");
    when(rs.getString("name")).thenReturn("Match Result (1X2)");
    when(rs.getString("status")).thenReturn("OPEN");
    when(rs.getInt("display_order")).thenReturn(1);
    assertThat(invokeMapper(captor, rs)).isEqualTo(expected);
  }

  @Test
  @DisplayName("SelectionRepository maps ordered selections and preserves odds/version/validUntil")
  void selectionRepository() throws Exception {
    StatementSpec statement = statementSpec();
    UUID selectionId = UUID.randomUUID();
    UUID marketId = UUID.randomUUID();
    SelectionRepository.StoredSelection expected =
        new SelectionRepository.StoredSelection(
            selectionId,
            marketId,
            "HOME",
            MarketStatus.OPEN,
            new BigDecimal("2.10"),
            1L,
            NOW.plusSeconds(60),
            0);
    ArgumentCaptor<RowMapper<SelectionRepository.StoredSelection>> captor =
        stubRowMapperQuery(statement, List.of(expected));
    SelectionRepository repository = new SelectionRepository(jdbcClient(statement));

    assertThat(repository.findByMarketIdOrdered(marketId)).containsExactly(expected);
    ResultSet rs = mock(ResultSet.class);
    when(rs.getString("id")).thenReturn(selectionId.toString());
    when(rs.getString("market_id")).thenReturn(marketId.toString());
    when(rs.getString("selection_code")).thenReturn("HOME");
    when(rs.getString("status")).thenReturn("OPEN");
    when(rs.getBigDecimal("odds_value")).thenReturn(new BigDecimal("2.10"));
    when(rs.getLong("odds_version")).thenReturn(1L);
    when(rs.getObject("valid_until", OffsetDateTime.class)).thenReturn(db(NOW.plusSeconds(60)));
    when(rs.getInt("display_order")).thenReturn(0);
    assertThat(invokeMapper(captor, rs)).isEqualTo(expected);
  }

  @Test
  @DisplayName("LeagueRepository maps the active league row and inserts idempotently")
  void leagueRepository() throws Exception {
    StatementSpec statement = statementSpec();
    UUID leagueId = UUID.randomUUID();
    com.gnovoab.virtualsports.football.engine.league.League expected =
        new com.gnovoab.virtualsports.football.engine.league.League(
            leagueId,
            "virtual-league-s1",
            "Virtual Soccer League — Slice 1",
            "2026",
            "ACTIVE",
            NOW);
    ArgumentCaptor<RowMapper<com.gnovoab.virtualsports.football.engine.league.League>> captor =
        stubRowMapperQuery(statement, List.of(expected));
    when(statement.update()).thenReturn(1);
    var repository =
        new com.gnovoab.virtualsports.football.engine.league.persistence.LeagueRepository(
            jdbcClient(statement));

    assertThat(repository.findActive()).contains(expected);
    repository.insertIfAbsent(expected);
    ResultSet rs = mock(ResultSet.class);
    when(rs.getString("id")).thenReturn(leagueId.toString());
    when(rs.getString("code")).thenReturn("virtual-league-s1");
    when(rs.getString("name")).thenReturn("Virtual Soccer League — Slice 1");
    when(rs.getString("season")).thenReturn("2026");
    when(rs.getString("status")).thenReturn("ACTIVE");
    when(rs.getObject("created_at", OffsetDateTime.class)).thenReturn(db(NOW));
    assertThat(invokeMapper(captor, rs)).isEqualTo(expected);
  }
}
