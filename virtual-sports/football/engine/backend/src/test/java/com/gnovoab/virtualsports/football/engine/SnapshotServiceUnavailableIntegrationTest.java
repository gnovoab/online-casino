package com.gnovoab.virtualsports.football.engine;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.virtualsports.football.engine.testsupport.JwtTestSupport;
import com.gnovoab.virtualsports.football.engine.testsupport.MutableClock;
import java.security.KeyPair;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(
    properties = {
      "spring.flyway.user=test",
      "spring.flyway.password=test",
      "engine.scheduler.enabled=false",
      "engine.relay.enabled=false",
      "spring.datasource.hikari.connection-init-sql=SET lock_timeout = '100ms'"
    })
@AutoConfigureMockMvc
@Import(SnapshotServiceUnavailableIntegrationTest.ClockOverride.class)
@Testcontainers
@DisplayName("Engine Snapshot API — PostgreSQL 55P03 lock timeout maps to 503 SERVICE_UNAVAILABLE")
class SnapshotServiceUnavailableIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  private static final String KID = "reader-key-1";
  private static final KeyPair KEYS = JwtTestSupport.rsaKeyPair();
  private static final MutableClock CLOCK = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));

  @DynamicPropertySource
  static void snapshotProperties(DynamicPropertyRegistry registry) {
    registry.add("engine.snapshot.enabled", () -> "true");
    registry.add(
        "engine.snapshot.readers.virtual-football-sportsbook.public-keys",
        () -> JwtTestSupport.publicKeysJson(KID, KEYS.getPublic()));
    registry.add("engine.snapshot.rate-limit-per-minute", () -> "100");
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class ClockOverride {
    @Bean
    @Primary
    Clock testClock() {
      return CLOCK;
    }
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private DataSource dataSource;

  private String validToken() {
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("alg", "RS256");
    header.put("typ", "JWT");
    header.put("kid", KID);
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", "virtual-football-sportsbook");
    claims.put("sub", "virtual-football-sportsbook");
    claims.put("aud", "virtual-football-engine-snapshot");
    claims.put("iat", CLOCK.instant().getEpochSecond());
    claims.put("exp", CLOCK.instant().getEpochSecond() + 60);
    claims.put("jti", UUID.randomUUID().toString());
    claims.put("scope", "SNAPSHOT_READER");
    return JwtTestSupport.token(KEYS.getPrivate(), header, claims);
  }

  @Test
  @DisplayName("a blocked read transaction (55P03) returns retryable 503 RFC 7807 and recovers")
  void lockTimeoutMapsTo503() throws Exception {
    try (Connection lockConnection = dataSource.getConnection()) {
      lockConnection.setAutoCommit(false);
      try (Statement statement = lockConnection.createStatement()) {
        statement.execute("LOCK TABLE matches IN ACCESS EXCLUSIVE MODE");
      }
      mockMvc
          .perform(get("/v1/matches/active").header("Authorization", "Bearer " + validToken()))
          .andExpect(status().isServiceUnavailable())
          .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
          .andExpect(header().string("Cache-Control", "no-store"))
          .andExpect(header().exists("X-Correlation-Id"))
          .andExpect(
              jsonPath("$.type").value("https://engine.gnovoab.com/errors/service-unavailable"))
          .andExpect(jsonPath("$.title").value("Service Unavailable"))
          .andExpect(jsonPath("$.status").value(503))
          .andExpect(
              jsonPath("$.detail")
                  .value(
                      "Snapshot service is temporarily unavailable. Retry with bounded backoff."))
          .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"));
      lockConnection.rollback();
    }

    mockMvc
        .perform(get("/v1/matches/active").header("Authorization", "Bearer " + validToken()))
        .andExpect(status().isOk());
  }
}
