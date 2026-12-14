package com.gnovoab.casino.shared.config;

import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.retry.RetryRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Binds Resilience4j circuit-breaker and retry registries to Micrometer. The
 * resilience4j-spring-boot3 metrics auto-configuration does not activate under Spring Boot 4 (its
 * Micrometer ordering hooks reference relocated Boot 3 packages), so the {@code resilience4j_*}
 * meters would otherwise be missing from {@code /actuator/prometheus}. Spring Boot binds every
 * {@code MeterBinder} bean.
 */
@Configuration(proxyBeanMethods = false)
public class Resilience4jMetricsConfig {

  @Bean
  TaggedCircuitBreakerMetrics circuitBreakerMetrics(CircuitBreakerRegistry registry) {
    return TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(registry);
  }

  @Bean
  TaggedRetryMetrics retryMetrics(RetryRegistry registry) {
    return TaggedRetryMetrics.ofRetryRegistry(registry);
  }
}
