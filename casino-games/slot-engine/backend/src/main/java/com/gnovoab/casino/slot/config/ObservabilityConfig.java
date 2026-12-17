package com.gnovoab.casino.slot.config;

import com.gnovoab.casino.slot.shared.SensitiveHeaderObservationFilter;
import io.micrometer.observation.ObservationFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ObservabilityConfig {

  @Bean
  public ObservationFilter sensitiveHeaderObservationFilter() {
    return new SensitiveHeaderObservationFilter();
  }
}
