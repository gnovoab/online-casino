package com.gnovoab.casino.slot.config;

import com.gnovoab.casino.slot.auth.HttpJwksFetcher;
import com.gnovoab.casino.slot.auth.JwksCache;
import com.gnovoab.casino.slot.auth.JwksFetcher;
import com.gnovoab.casino.slot.auth.JwksPlayerJwtVerifier;
import com.gnovoab.casino.slot.auth.PlayerJwtVerifier;
import com.gnovoab.casino.slot.shared.MicrometerTracePropagation;
import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.shared.TracePropagation;
import io.micrometer.tracing.Tracer;
import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration
@EnableConfigurationProperties(AuthProperties.class)
public class AuthConfig {

  private static final Logger LOG = LoggerFactory.getLogger(AuthConfig.class);

  @Bean
  public TracePropagation tracePropagation(Tracer tracer) {
    return new MicrometerTracePropagation(tracer);
  }

  @Bean
  public JwksFetcher jwksFetcher(
      AuthProperties properties, TracePropagation tracePropagation, Environment environment) {
    properties.validate(environment);
    return new HttpJwksFetcher(
        properties.jwksUri(environment),
        Duration.ofMillis(properties.getConnectTimeoutMs()),
        Duration.ofMillis(properties.getReadTimeoutMs()),
        tracePropagation);
  }

  @Bean
  public JwksCache jwksCache(
      JwksFetcher jwksFetcher,
      Clock clock,
      AuthProperties properties,
      SlotMetrics slotMetrics,
      Environment environment) {
    properties.validate(environment);
    return new JwksCache(
        jwksFetcher,
        clock,
        Duration.ofSeconds(properties.getCacheDefaultMaxAgeSeconds()),
        Duration.ofSeconds(properties.getUnknownKidCooldownSeconds()),
        slotMetrics);
  }

  @Bean
  public PlayerJwtVerifier playerJwtVerifier(
      JwksCache jwksCache, Clock clock, AuthProperties properties, Environment environment) {
    properties.validate(environment);
    return new JwksPlayerJwtVerifier(
        jwksCache,
        clock,
        properties.getIssuer(),
        properties.getAudience(),
        properties.getMaxTokenLength());
  }

  @Bean
  @ConditionalOnProperty(
      prefix = "slot.auth",
      name = "startup-prefetch-enabled",
      havingValue = "true",
      matchIfMissing = true)
  public ApplicationRunner jwksStartupWarmup(JwksCache jwksCache) {
    return args -> {
      try {
        jwksCache.warmUp();
      } catch (RuntimeException ex) {
        LOG.warn("JWKS startup warmup failed: {}", ex.getClass().getSimpleName());
      }
    };
  }
}
