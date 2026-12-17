package com.gnovoab.virtualsports.football.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {"spring.flyway.user=test", "spring.flyway.password=test"})
@AutoConfigureMockMvc
@Testcontainers
@DisplayName("Engine Production Hygiene — Docs, Metrics & Deny-By-Default Outside Dev")
class OpenApiDisabledInProdTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;

  @Test
  @DisplayName("GET /v3/api-docs and /swagger-ui/index.html are 403 outside dev")
  void openApiAndSwaggerAreBlockedOutsideDev() throws Exception {
    mockMvc.perform(get("/v3/api-docs")).andExpect(status().isForbidden());
    mockMvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isForbidden());
    mockMvc.perform(get("/swagger-ui/index.html")).andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("Metrics endpoints are unauthenticated-401 and leak no metrics content")
  void metricsAreNotExposedOutsideDev() throws Exception {
    MvcResult result =
        mockMvc
            .perform(get("/actuator/prometheus"))
            .andExpect(status().isUnauthorized())
            .andReturn();
    assertThat(result.getResponse().getContentAsString())
        .doesNotContain("# HELP")
        .doesNotContain("http_server_requests");
    mockMvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName("Health stays minimal outside dev")
  void healthIsMinimalOutsideDev() throws Exception {
    mockMvc
        .perform(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"))
        .andExpect(jsonPath("$.components").doesNotExist())
        .andExpect(jsonPath("$.details").doesNotExist());
  }

  @Test
  @DisplayName("Non-public routes are deny-by-default with RFC 7807 401")
  void protectedAndUnknownRoutesFailClosedWith401() throws Exception {
    mockMvc
        .perform(get("/v1/matches/active"))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.type").value("https://engine.gnovoab.com/errors/unauthorized"))
        .andExpect(jsonPath("$.title").value("Unauthorized"))
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(
            jsonPath("$.detail")
                .value("Missing, invalid, or expired snapshot reader authentication credentials."))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    mockMvc
        .perform(get("/v1/matches/active").header("Authorization", "Bearer disabled-toggle"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(
            jsonPath("$.detail")
                .value("Missing, invalid, or expired snapshot reader authentication credentials."))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    mockMvc
        .perform(get("/v1/matches/vf-20261217-001/snapshot"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(
            jsonPath("$.detail")
                .value("Missing, invalid, or expired snapshot reader authentication credentials."))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    mockMvc
        .perform(get("/unmapped-route"))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("https://engine.gnovoab.com/errors/unauthorized"))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
  }
}
