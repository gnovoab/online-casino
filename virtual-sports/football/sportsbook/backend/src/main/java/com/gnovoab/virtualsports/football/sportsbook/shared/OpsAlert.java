package com.gnovoab.virtualsports.football.sportsbook.shared;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Bounded-tag operational alert/log emitter (no PII/JWT; identifiers only as log join keys). */
@Component
public class OpsAlert {

  private static final Logger LOG = LoggerFactory.getLogger(OpsAlert.class);

  private final MeterRegistry meterRegistry;

  public OpsAlert(MeterRegistry meterRegistry) {
    this.meterRegistry = meterRegistry;
  }

  public void warn(String code, String reference) {
    Counter.builder("vs.alerts.total")
        .tag("severity", "WARN")
        .tag("code", code)
        .register(meterRegistry)
        .increment();
    LOG.warn("ops_alert severity=WARN code={} ref={}", code, reference);
  }

  public void error(String code, String reference) {
    Counter.builder("vs.alerts.total")
        .tag("severity", "ERROR")
        .tag("code", code)
        .register(meterRegistry)
        .increment();
    LOG.error("ops_alert severity=ERROR code={} ref={}", code, reference);
  }
}
