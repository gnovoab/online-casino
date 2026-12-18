package com.gnovoab.virtualsports.football.sportsbook.quarantine;

import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Quarantine SLA monitor using the injected Clock: emits bounded structured WARN at 1h from
 * matches.quarantined_at, ERROR escalation at 18h (before the strict &lt; 20h SLA), and ERROR
 * breach at 20h. seriesId is only a log join key (never a metric tag); no PII/JWT is logged.
 */
@Component
@ConditionalOnProperty(
    name = "football.workers.enabled",
    havingValue = "true",
    matchIfMissing = true)
public class QuarantineSlaMonitor {

  static final Duration WARN_AFTER = Duration.ofHours(1);
  static final Duration ESCALATE_AFTER = Duration.ofHours(18);
  static final Duration BREACH_AFTER = Duration.ofHours(20);

  private final MatchReadModelService readModel;
  private final OpsAlert opsAlert;
  private final Clock clock;
  private final boolean schedulingEnabled;

  public QuarantineSlaMonitor(
      MatchReadModelService readModel,
      OpsAlert opsAlert,
      Clock clock,
      @Value("${football.workers.scheduling-enabled:true}") boolean schedulingEnabled) {
    this.readModel = readModel;
    this.opsAlert = opsAlert;
    this.clock = clock;
    this.schedulingEnabled = schedulingEnabled;
  }

  @Scheduled(fixedDelayString = "${football.quarantine.sla-poll-interval-ms:60000}")
  public void scheduledCheck() {
    if (!schedulingEnabled) {
      return;
    }
    checkOnce();
  }

  /** Evaluates every quarantined match once; returns number of alerts emitted. */
  public int checkOnce() {
    Instant now = clock.instant();
    int alerted = 0;
    for (MatchRow match : readModel.findQuarantinedMatches()) {
      Instant since = match.quarantinedAt();
      if (since == null) {
        continue;
      }
      Duration age = Duration.between(since, now);
      if (age.compareTo(BREACH_AFTER) >= 0) {
        opsAlert.error("QUARANTINE_SLA_BREACHED_20H", match.seriesId());
        alerted++;
      } else if (age.compareTo(ESCALATE_AFTER) >= 0) {
        opsAlert.error("QUARANTINE_SLA_ESCALATION", match.seriesId());
        alerted++;
      } else if (age.compareTo(WARN_AFTER) >= 0) {
        opsAlert.warn("QUARANTINE_SLA_1H", match.seriesId());
        alerted++;
      }
    }
    return alerted;
  }
}
