package com.gnovoab.casino;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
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
@DisplayName("Production Hygiene — Swagger & OpenAPI Disabled Outside Dev Profile")
class OpenApiDisabledInProdTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;

  @Test
  @DisplayName("GET /v3/api-docs is blocked outside dev profile")
  void openApiJsonIsNotExposedOutsideDev() throws Exception {
    mockMvc.perform(get("/v3/api-docs")).andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("GET /swagger-ui/index.html is blocked outside dev profile")
  void swaggerUiIsNotExposedOutsideDev() throws Exception {
    mockMvc.perform(get("/swagger-ui/index.html")).andExpect(status().isForbidden());
  }
}
