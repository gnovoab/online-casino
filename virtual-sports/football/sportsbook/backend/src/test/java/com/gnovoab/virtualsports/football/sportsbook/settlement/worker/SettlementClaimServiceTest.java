package com.gnovoab.virtualsports.football.sportsbook.settlement.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.config.SettlementProperties;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementOutboxRepository;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementOutboxRow;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class SettlementClaimServiceTest {

  @Test
  void claimsDueWithLeaseTtlAndBatchSize() {
    SettlementOutboxRepository repo = mock(SettlementOutboxRepository.class);
    SettlementProperties props =
        new SettlementProperties(
            7,
            4,
            Duration.ofSeconds(45),
            1000,
            Duration.ofSeconds(5),
            Duration.ofSeconds(30),
            Duration.ofHours(1),
            Duration.ofHours(20),
            List.of(Duration.ofSeconds(30)),
            Duration.ofSeconds(60),
            20);
    Instant now = Instant.parse("2026-12-17T12:00:00Z");
    SettlementOutboxRow row = mock(SettlementOutboxRow.class);
    when(repo.claimDue(now, now.plusSeconds(45), "owner", 7)).thenReturn(List.of(row));
    SettlementClaimService service = new SettlementClaimService(repo, props);
    assertThat(service.claimDue(now, "owner")).containsExactly(row);
    verify(repo).claimDue(now, now.plusSeconds(45), "owner", 7);
  }
}
