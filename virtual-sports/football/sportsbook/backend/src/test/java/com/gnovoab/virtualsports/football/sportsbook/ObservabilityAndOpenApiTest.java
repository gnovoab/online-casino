package com.gnovoab.virtualsports.football.sportsbook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {"spring.flyway.user=test", "spring.flyway.password=test"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName(
    "Sportsbook Walking Skeleton — Actuator Health, Metrics & OpenAPI 3.1 (JSON, YAML, HTML)")
class ObservabilityAndOpenApiTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;

  @Test
  @DisplayName("GET /actuator/health returns 200 UP")
  void actuatorHealthReturnsUp() throws Exception {
    mockMvc
        .perform(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"));
  }

  @Test
  @DisplayName("GET /actuator/health/liveness and readiness return 200 UP")
  void livenessAndReadinessProbesReturnUp() throws Exception {
    mockMvc
        .perform(get("/actuator/health/liveness"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"));
    mockMvc
        .perform(get("/actuator/health/readiness"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"));
  }

  @Test
  @DisplayName("GET /v3/api-docs returns OpenAPI 3.1 JSON under dev profile")
  void openApiJsonIsServedInDev() throws Exception {
    mockMvc
        .perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(
            jsonPath("$.info.title").value("Virtual Football Sportsbook — Player API (Slice 1)"));
  }

  @Test
  @DisplayName("GET /v3/api-docs.yaml returns OpenAPI 3.1 YAML under dev profile")
  void openApiYamlIsServedInDev() throws Exception {
    mockMvc
        .perform(get("/v3/api-docs.yaml"))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("openapi:")));
  }

  @Test
  @DisplayName("GET /swagger-ui/index.html returns Swagger UI HTML under dev profile")
  void swaggerUiHtmlIsServedInDev() throws Exception {
    mockMvc
        .perform(get("/swagger-ui/index.html"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML));
  }

  @Test
  @DisplayName("GET /actuator/prometheus exposes HTTP and HikariCP metrics under dev profile")
  void prometheusMetricsAreServedInDev() throws Exception {
    mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());

    String body =
        mockMvc
            .perform(get("/actuator/prometheus"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(body)
        .contains("http_server_requests_seconds_count")
        .contains("hikaricp_connections_active");
  }

  @Test
  @DisplayName("GET /actuator/metrics is not anonymously exposed under dev profile")
  void actuatorMetricsIsNotPermittedInDev() throws Exception {
    mockMvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized());
  }
}
