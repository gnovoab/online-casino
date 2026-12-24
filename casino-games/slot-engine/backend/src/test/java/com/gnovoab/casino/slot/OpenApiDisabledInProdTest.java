package com.gnovoab.casino.slot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("Production Hygiene — Docs/Metrics Disabled & Structured Logging Outside Dev")
class OpenApiDisabledInProdTest {

  @DynamicPropertySource
  static void databaseProperties(DynamicPropertyRegistry registry) {
    SlotEnginePostgres.register(registry);
    // No dev/test profile here, so the JWKS URL policy requires HTTPS. Never fetched.
    registry.add("slot.auth.jwks-url", () -> "https://casino.invalid/.well-known/jwks.json");
    registry.add("slot.auth.startup-prefetch-enabled", () -> "false");
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private Environment environment;

  @Test
  @DisplayName("GET /v3/api-docs is blocked with 403 outside dev profile")
  void openApiJsonIsNotExposedOutsideDev() throws Exception {
    mockMvc
        .perform(get("/v3/api-docs"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
  }

  @Test
  @DisplayName("GET /swagger-ui/index.html is blocked with 403 outside dev profile")
  void swaggerUiIsNotExposedOutsideDev() throws Exception {
    mockMvc.perform(get("/swagger-ui/index.html")).andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("Prometheus and metrics endpoints are not exposed outside dev profile")
  void metricsAreNotExposedOutsideDev() throws Exception {
    MvcResult prometheus =
        mockMvc
            .perform(get("/actuator/prometheus"))
            .andExpect(status().isUnauthorized())
            .andReturn();
    assertNoMetricsContent(prometheus.getResponse().getContentAsString());

    MvcResult metrics =
        mockMvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized()).andReturn();
    assertNoMetricsContent(metrics.getResponse().getContentAsString());
  }

  @Test
  @DisplayName("Actuator health stays minimal outside dev profile")
  void healthIsMinimalOutsideDev() throws Exception {
    mockMvc
        .perform(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"))
        .andExpect(jsonPath("$.components").doesNotExist())
        .andExpect(jsonPath("$.details").doesNotExist());
  }

  @Test
  @DisplayName("Unauthenticated /v1/slots/** requests are rejected with 401 outside dev")
  void unauthenticatedSlotRoutesAreUnauthorized() throws Exception {
    for (String path :
        List.of(
            "/v1/slots/info", "/v1/slots/classic-3reel/config", "/v1/slots/classic-3reel/rounds")) {
      mockMvc
          .perform(get(path))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    }
  }

  @Test
  @DisplayName("Correlation ID is echoed on a 401 error response")
  void correlationIdIsEchoedOnUnauthorizedResponse() throws Exception {
    mockMvc
        .perform(get("/v1/slots/classic-3reel/config").header("X-Correlation-Id", "corr-401-abc"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string("X-Correlation-Id", "corr-401-abc"))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
  }

  @Test
  @DisplayName("Production defaults use ECS structured logs and disable springdoc")
  void productionDefaultsAreHardened() {
    assertThat(environment.getProperty("logging.structured.format.console")).isEqualTo("ecs");
    assertThat(environment.getProperty("springdoc.api-docs.enabled")).isEqualTo("false");
    assertThat(environment.getProperty("springdoc.swagger-ui.enabled")).isEqualTo("false");
    assertThat(environment.getProperty("management.endpoints.web.exposure.include"))
        .isEqualTo("health");
  }

  private static void assertNoMetricsContent(String body) {
    assertThat(body)
        .doesNotContain("# HELP")
        .doesNotContain("# TYPE")
        .doesNotContain("http_server_requests")
        .doesNotContain("hikaricp_");
  }
}
