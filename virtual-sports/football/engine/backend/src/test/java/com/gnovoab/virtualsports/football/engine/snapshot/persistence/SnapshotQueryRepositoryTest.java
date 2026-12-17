package com.gnovoab.virtualsports.football.engine.snapshot.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

@DisplayName("SnapshotQueryRepository — empty series-id short-circuits")
class SnapshotQueryRepositoryTest {

  @Test
  @DisplayName("empty seriesIds skip all related-row queries without touching JDBC")
  void emptySeriesIdsDoNotQuery() {
    JdbcClient jdbcClient = mock(JdbcClient.class);
    SnapshotQueryRepository repository = new SnapshotQueryRepository(jdbcClient);

    assertThat(repository.findMarketsBySeriesIds(List.of())).isEmpty();
    assertThat(repository.findSelectionsBySeriesIds(List.of())).isEmpty();
    assertThat(repository.findResultsBySeriesIds(List.of())).isEmpty();
    verifyNoInteractions(jdbcClient);
  }
}
