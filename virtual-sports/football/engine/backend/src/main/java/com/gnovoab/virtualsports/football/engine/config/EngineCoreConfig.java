package com.gnovoab.virtualsports.football.engine.config;

import com.gnovoab.virtualsports.football.engine.league.FixtureSchedule;
import com.gnovoab.virtualsports.football.engine.league.SchedulerProperties;
import com.gnovoab.virtualsports.football.engine.match.simulation.MatchSimulator;
import com.gnovoab.virtualsports.football.engine.match.simulation.SelectionOutcomeResolver;
import com.gnovoab.virtualsports.football.engine.odds.OddsCalculator;
import com.gnovoab.virtualsports.football.engine.odds.OddsSnapshotFactory;
import com.gnovoab.virtualsports.football.engine.odds.pricing.DeterministicOddsCalculator;
import com.gnovoab.virtualsports.football.engine.outbox.TraceHeadersFactory;
import com.gnovoab.virtualsports.football.engine.simulation.RngFactory;
import com.gnovoab.virtualsports.football.engine.simulation.SeededRng;
import com.gnovoab.virtualsports.football.engine.snapshot.SnapshotMapper;
import io.micrometer.tracing.Tracer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Deterministic core wiring (RngPort factory, pricing, simulation, outbox trace headers). */
@Configuration
public class EngineCoreConfig {

  @Bean
  public RngFactory rngFactory() {
    return SeededRng::new;
  }

  @Bean
  public OddsCalculator oddsCalculator(RngFactory rngFactory) {
    return new DeterministicOddsCalculator(rngFactory);
  }

  @Bean
  public OddsSnapshotFactory oddsSnapshotFactory() {
    return new OddsSnapshotFactory();
  }

  @Bean
  public MatchSimulator matchSimulator(RngFactory rngFactory, SchedulerProperties properties) {
    return new MatchSimulator(rngFactory, properties.matchDurationMinutes());
  }

  @Bean
  public SelectionOutcomeResolver selectionOutcomeResolver() {
    return new SelectionOutcomeResolver();
  }

  @Bean
  public FixtureSchedule fixtureSchedule(SchedulerProperties properties) {
    return new FixtureSchedule(properties.matchDurationMinutes(), properties.fixtureLeadMinutes());
  }

  @Bean
  public TraceHeadersFactory traceHeadersFactory(ObjectProvider<Tracer> tracerProvider) {
    return new TraceHeadersFactory(tracerProvider.getIfAvailable());
  }

  @Bean
  public SnapshotMapper snapshotMapper() {
    return new SnapshotMapper();
  }
}
