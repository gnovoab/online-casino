package com.gnovoab.virtualsports.football.sportsbook.quarantine.replay;

import com.gnovoab.virtualsports.football.sportsbook.config.FeedProperties;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Short transactional claim of replay-requested quarantined matches with a fresh lease token. */
@Service
public class ReplayClaimService {

  private final MatchReadModelService readModel;
  private final FeedProperties properties;
  private final Clock clock;

  public ReplayClaimService(
      MatchReadModelService readModel, FeedProperties properties, Clock clock) {
    this.readModel = readModel;
    this.properties = properties;
    this.clock = clock;
  }

  @Transactional
  public List<MatchRow> claim(String leaseOwner) {
    Instant now = clock.instant();
    return readModel.claimReplayRequests(
        properties.replayBatchSize(), leaseOwner, now, properties.replayLeaseTtl());
  }
}
