package com.gnovoab.casino.shared.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

// Runs without the dev profile so the production deny-by-default security baseline is verified.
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
@DisplayName("Hostile Input Security Regression Tests (SEC-1, WI-OC-03)")
class HostileInputSecurityTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;

  @ParameterizedTest(name = "{0} {1} -> 401 Unauthorized")
  @CsvSource({
    "GET, /v1/players/me/self-exclusions",
    "GET, /v1/players/%6de/self-exclusions",
    "POST, /v1/players/me/%73elf-exclusions",
    "GET, /v1/wallets/%6de",
    "POST, /V1/players/me/self-exclusions",
    "GET, /v1/PLAYERS/me/self-exclusions",
    "POST, /v1/AUTH/login",
    "POST, /v1/AUTH/register",
    "POST, /v1/AUTH/refresh",
    "POST, /v1/AUTH/logout"
  })
  @DisplayName("Percent-encoded and case-varied protected paths fail closed with 401 Unauthorized")
  void hostileProtectedPathsFailClosedWith401(HttpMethod method, String path) throws Exception {
    mockMvc
        .perform(request(method, URI.create(path)))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
  }

  @ParameterizedTest(name = "POST {0} without CSRF headers -> 403 Forbidden")
  @ValueSource(strings = {"/v1/auth/%72efresh", "/v1/auth/%6cogout"})
  @DisplayName(
      "Percent-encoded auth routes keep CSRF guards and Cache-Control: no-store instead of"
          + " bypassing the filter chain")
  void percentEncodedAuthRoutesKeepCsrfGuards(String path) throws Exception {
    mockMvc
        .perform(request(HttpMethod.POST, URI.create(path)))
        .andExpect(status().isForbidden())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().string(HttpHeaders.VARY, HttpHeaders.ORIGIN))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(403))
        .andExpect(jsonPath("$.errorCode").value("CSRF_ORIGIN_REJECTED"));
  }

  @ParameterizedTest(name = "GET {0} -> 403 Forbidden")
  @ValueSource(strings = {"/v3/api-docs", "/v3/%61pi-docs", "/%73wagger-ui/index.html"})
  @DisplayName(
      "Production API-docs restrictions classify percent-encoded paths canonically with 403")
  void percentEncodedApiDocsPathsAreRestrictedWith403(String path) throws Exception {
    mockMvc.perform(request(HttpMethod.GET, URI.create(path))).andExpect(status().isForbidden());
  }

  @ParameterizedTest(name = "{0} {1} -> 400 Bad Request")
  @CsvSource({
    "GET, /v1/players/%2e%2e/%2e%2e/wallets/me",
    "GET, /v1/players/me/%2f..%2fwallets/me",
    "POST, /v1/players/me/%252e%252e/self-exclusions",
    "POST, /v1/players/me/%2e%2e/self-exclusions"
  })
  @DisplayName(
      "Traversal, encoded-slash, and double-encoded protected paths are rejected with 400 and"
          + " never bypass security or fail with 500")
  void traversalAndDoubleEncodedPathsAreRejectedWith400(HttpMethod method, String path)
      throws Exception {
    mockMvc.perform(request(method, URI.create(path))).andExpect(status().isBadRequest());
  }
}
