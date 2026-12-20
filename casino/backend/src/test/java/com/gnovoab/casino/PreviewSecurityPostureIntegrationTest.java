package com.gnovoab.casino;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

// Preview-only profile proves security posture without any dev defaults; combining dev+preview in
// either order is rejected fail-closed (see PreviewStartupValidatorTest).
@SpringBootTest(
    properties = {
      "casino.preview.enabled=true",
      "casino.security.identity-hash.pepper=test-preview-identity-pepper",
      "DB_URL=jdbc:postgresql://localhost:5432/casino"
    })
@AutoConfigureMockMvc
@ActiveProfiles("preview")
@Testcontainers
@DisplayName("Preview Security Posture — Isolated From Dev Defaults (board #199, M1/M4)")
class PreviewSecurityPostureIntegrationTest {

  private static final String PREVIEW_ORIGIN = "http://127.0.0.1:14173";

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;

  @Test
  @DisplayName("OpenAPI and Swagger remain forbidden while preview hides dev permitAll")
  void apiDocsAndSwaggerForbiddenInPreview() throws Exception {
    mockMvc.perform(get("/v3/api-docs")).andExpect(status().isForbidden());
    mockMvc.perform(get("/swagger-ui/index.html")).andExpect(status().isForbidden());
    mockMvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("Prometheus and metrics are not exposed/permitAll in preview")
  void metricsEndpointsNotExposedInPreview() throws Exception {
    MvcResult prometheus =
        mockMvc
            .perform(get("/actuator/prometheus"))
            .andExpect(status().isUnauthorized())
            .andReturn();
    MvcResult metrics =
        mockMvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized()).andReturn();
    for (MvcResult result : new MvcResult[] {prometheus, metrics}) {
      assertThat(result.getResponse().getContentAsString())
          .doesNotContain("# HELP")
          .doesNotContain("http_server_requests")
          .doesNotContain("hikaricp_");
    }
  }

  @Test
  @DisplayName("Internal API is denied fail-closed in preview and health stays minimal")
  void internalDeniedAndHealthMinimalInPreview() throws Exception {
    mockMvc
        .perform(
            get("/v1/internal/wallets/" + UUID.randomUUID() + "/ledger-entries")
                .queryParam("externalReferenceId", "round-001")
                .queryParam("type", "WAGER")
                .queryParam("gameId", "classic-3reel"))
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

    mockMvc
        .perform(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"))
        .andExpect(jsonPath("$.components").doesNotExist())
        .andExpect(jsonPath("$.details").doesNotExist());
  }

  @Test
  @DisplayName("CORS accepts only the exact loopback preview origin, not dev defaults")
  void corsAllowsOnlyExactPreviewOrigin() throws Exception {
    mockMvc
        .perform(
            options("/v1/auth/refresh")
                .header(HttpHeaders.ORIGIN, PREVIEW_ORIGIN)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, PREVIEW_ORIGIN))
        .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));

    for (String origin :
        new String[] {"http://localhost:5173", "http://127.0.0.2:14173", "https://evil.example"}) {
      mockMvc
          .perform(
              options("/v1/auth/refresh")
                  .header(HttpHeaders.ORIGIN, origin)
                  .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
          .andExpect(status().isForbidden())
          .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }
  }
}
