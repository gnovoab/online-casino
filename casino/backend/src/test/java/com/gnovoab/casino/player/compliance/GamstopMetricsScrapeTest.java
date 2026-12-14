package com.gnovoab.casino.player.compliance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.time.LocalDate;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("[P1-NFR-OBS] GAMSTOP observation timer is scrapable on success and error paths")
class GamstopMetricsScrapeTest {

  private static final String TIMER = "casino.gamstop.check";

  private PrometheusMeterRegistry meters;
  private SimulatedGamstopAdapter adapter;

  @BeforeEach
  void setUp() {
    meters = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    ObservationRegistry observations = ObservationRegistry.create();
    observations.observationConfig().observationHandler(new DefaultMeterObservationHandler(meters));
    adapter = new SimulatedGamstopAdapter(observations);
  }

  @Test
  @DisplayName("Success and exception paths register timers with the identical tag key set")
  void errorPathKeepsOutcomeTagKey() {
    adapter.check(request("someone@example.com"));
    GamstopCheckRequest broken = mock(GamstopCheckRequest.class);
    when(broken.email()).thenThrow(new IllegalStateException("simulated upstream failure"));
    assertThatThrownBy(() -> adapter.check(broken)).isInstanceOf(IllegalStateException.class);

    Set<Timer> timers = Set.copyOf(meters.find(TIMER).timers());
    assertThat(timers).hasSize(2);
    Set<Set<String>> keySets =
        timers.stream()
            .map(t ->
                t.getId().getTags().stream().map(tag -> tag.getKey()).collect(Collectors.toSet()))
            .collect(Collectors.toSet());
    assertThat(keySets)
        .hasSize(1)
        .first()
        .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.collection(String.class))
        .contains(SimulatedGamstopAdapter.OUTCOME_KEY, "error");

    assertThat(meters.find(TIMER).tag(SimulatedGamstopAdapter.OUTCOME_KEY, "NOT_EXCLUDED").timer())
        .isNotNull();
    assertThat(meters.find(TIMER).tag(SimulatedGamstopAdapter.OUTCOME_KEY, "ERROR").timer())
        .isNotNull();

    String scrape = meters.scrape();
    assertThat(scrape)
        .contains("casino_gamstop_check_seconds_count")
        .contains("gamstop_outcome=\"NOT_EXCLUDED\"")
        .contains("gamstop_outcome=\"ERROR\"")
        .contains("error=\"IllegalStateException\"")
        .contains("error=\"none\"")
        .doesNotContain("someone@example.com");
  }

  private static GamstopCheckRequest request(String email) {
    return new GamstopCheckRequest("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA", email);
  }
}
