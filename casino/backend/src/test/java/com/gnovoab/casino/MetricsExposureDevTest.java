package com.gnovoab.casino;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.casino.player.compliance.GamstopCheckRequest;
import com.gnovoab.casino.player.compliance.GamstopPort;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("[P1-NFR-OBS] Prometheus metrics exposed under dev profile")
class MetricsExposureDevTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;
  @Autowired private GamstopPort gamstopPort;

  @Test
  @DisplayName("/actuator/prometheus exposes RED, HikariCP and Resilience4j metrics in dev")
  void prometheusExposesRedHikariAndResilience4jMetrics() throws Exception {
    // Generate traffic so lazily-registered meters (HTTP server, circuit breaker, retry) exist.
    mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());
    gamstopPort.check(
        new GamstopCheckRequest("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA", "a@b.test"));

    String body =
        mockMvc
            .perform(get("/actuator/prometheus"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(body)
        .contains("http_server_requests_seconds_count")
        .contains("http_server_requests_seconds_sum")
        .contains("hikaricp_connections_active")
        .contains("hikaricp_connections_max")
        .contains("resilience4j_circuitbreaker_state")
        .contains("resilience4j_circuitbreaker_calls_seconds")
        .contains("resilience4j_retry_calls_total");
  }
}
