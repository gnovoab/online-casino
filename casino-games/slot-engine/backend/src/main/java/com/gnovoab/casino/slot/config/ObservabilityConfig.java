package com.gnovoab.casino.slot.config;

import com.gnovoab.casino.slot.shared.SensitiveHeaderObservationFilter;
import com.gnovoab.casino.slot.shared.SlotMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ObservabilityConfig {

  @Bean
  public ObservationFilter sensitiveHeaderObservationFilter() {
    return new SensitiveHeaderObservationFilter();
  }

  @Bean
  public SlotMetrics slotMetrics(MeterRegistry meterRegistry) {
    return new SlotMetrics(meterRegistry);
  }
}
