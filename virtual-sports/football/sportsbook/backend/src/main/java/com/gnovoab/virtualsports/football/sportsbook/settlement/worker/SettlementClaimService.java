package com.gnovoab.virtualsports.football.sportsbook.settlement.worker;

import com.gnovoab.virtualsports.football.sportsbook.config.SettlementProperties;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementOutboxRepository;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementOutboxRow;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Short transactional claim of due outbox rows; commits before any HTTP call. */
@Service
public class SettlementClaimService {

  private final SettlementOutboxRepository outbox;
  private final SettlementProperties properties;

  public SettlementClaimService(
      SettlementOutboxRepository outbox, SettlementProperties properties) {
    this.outbox = outbox;
    this.properties = properties;
  }

  @Transactional
  public List<SettlementOutboxRow> claimDue(Instant now, String leaseOwner) {
    return outbox.claimDue(
        now, now.plus(properties.leaseTtl()), leaseOwner, properties.batchSize());
  }
}
