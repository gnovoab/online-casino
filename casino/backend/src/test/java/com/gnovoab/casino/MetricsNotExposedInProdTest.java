package com.gnovoab.casino;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

// Runs without the dev profile, so dev defaults must be opted into explicitly for this test.
@SpringBootTest(
    properties = {
      "casino.security.jwt.allow-ephemeral-keys=true",
      "casino.security.identity-hash.allow-dev-default=true",
      "casino.security.cors.allow-dev-default=true",
      "casino.security.internal-services.clients.slot-engine.keys.slot-engine-2026-01="
          + com.gnovoab.casino.shared.security.TestServiceKey.PUBLIC_PEM
    })
@AutoConfigureMockMvc
@Testcontainers
@DisplayName("[P1-NFR-OBS] Production Hygiene — Metrics Not Exposed Outside Dev Profile")
class MetricsNotExposedInProdTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;

  // Outside dev, neither endpoint is in management.endpoints.web.exposure.include and neither is
  // permitAll in SecurityConfig, so anyRequest().authenticated() rejects an anonymous request with
  // exactly 401 before endpoint resolution (it never reaches a 404). The body checks prove no
  // metrics content leaks either way.
  @Test
  @DisplayName(
      "GET /actuator/prometheus is 401 (unauthenticated, no permitAll) outside dev profile")
  void prometheusIsNotExposedOutsideDev() throws Exception {
    MvcResult result =
        mockMvc
            .perform(get("/actuator/prometheus"))
            .andExpect(status().isUnauthorized())
            .andReturn();

    assertNoMetricsContent(result.getResponse().getContentAsString());
  }

  @Test
  @DisplayName("GET /actuator/metrics is 401 (unauthenticated, no permitAll) outside dev profile")
  void metricsEndpointIsNotExposedOutsideDev() throws Exception {
    MvcResult result =
        mockMvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized()).andReturn();

    assertNoMetricsContent(result.getResponse().getContentAsString());
  }

  private static void assertNoMetricsContent(String body) {
    assertThat(body)
        .doesNotContain("# HELP")
        .doesNotContain("# TYPE")
        .doesNotContain("http_server_requests")
        .doesNotContain("hikaricp_");
  }

  @Test
  @DisplayName("GET /actuator/health stays minimal outside dev profile")
  void healthIsMinimalOutsideDev() throws Exception {
    mockMvc
        .perform(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"))
        .andExpect(jsonPath("$.components").doesNotExist())
        .andExpect(jsonPath("$.details").doesNotExist());
  }
}
