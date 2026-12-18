package com.gnovoab.virtualsports.football.sportsbook.quarantine.replay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.config.FeedProperties;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class ReplayClaimServiceTest {

  @Test
  void claimsWithConfiguredBatchAndLeaseTtl() {
    MatchReadModelService readModel = mock(MatchReadModelService.class);
    MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
    FeedProperties props =
        new FeedProperties(
            "t",
            "d",
            true,
            5,
            100,
            100,
            3,
            Duration.ofSeconds(45),
            URI.create("http://localhost"),
            false,
            "");
    ReplayClaimService service = new ReplayClaimService(readModel, props, clock);
    MatchRow row = mock(MatchRow.class);
    when(readModel.claimReplayRequests(3, "owner", clock.instant(), Duration.ofSeconds(45)))
        .thenReturn(List.of(row));
    assertThat(service.claim("owner")).containsExactly(row);
    verify(readModel).claimReplayRequests(3, "owner", clock.instant(), Duration.ofSeconds(45));
  }
}
