package com.gnovoab.virtualsports.football.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.virtualsports.football.engine.league.FixtureSchedule;
import com.gnovoab.virtualsports.football.engine.league.LeagueScheduler;
import com.gnovoab.virtualsports.football.engine.testsupport.JwtTestSupport;
import com.gnovoab.virtualsports.football.engine.testsupport.MutableClock;
import java.security.KeyPair;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    properties = {
      "spring.flyway.user=test",
      "spring.flyway.password=test",
      "engine.scheduler.enabled=false",
      "engine.relay.enabled=false"
    })
@AutoConfigureMockMvc
@Import(SnapshotApiIntegrationTest.ClockOverride.class)
@Testcontainers
@DisplayName("Engine Snapshot REST API — read-only contract, auth, rate limit, RFC 7807 errors")
class SnapshotApiIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  private static final String READER = "virtual-football-sportsbook";
  private static final String AUDIENCE = "virtual-football-engine-snapshot";
  private static final String KID = "reader-key-1";
  private static final KeyPair KEYS = JwtTestSupport.rsaKeyPair();
  private static final KeyPair OTHER_KEYS = JwtTestSupport.rsaKeyPair();
  private static final Instant BASE = Instant.parse("2026-12-17T12:00:00Z");
  private static final MutableClock CLOCK = new MutableClock(BASE);
  private static final AtomicInteger MINUTE_SEQUENCE = new AtomicInteger(0);
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private static final int RATE_LIMIT_PER_MINUTE = 10;

  @DynamicPropertySource
  static void snapshotProperties(DynamicPropertyRegistry registry) {
    registry.add("engine.snapshot.enabled", () -> "true");
    registry.add(
        "engine.snapshot.readers.virtual-football-sportsbook.public-keys",
        () -> JwtTestSupport.publicKeysJson(KID, KEYS.getPublic()));
    registry.add(
        "engine.snapshot.rate-limit-per-minute", () -> Integer.toString(RATE_LIMIT_PER_MINUTE));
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
  @Autowired private LeagueScheduler scheduler;
  @Autowired private FixtureSchedule fixtureSchedule;
  @Autowired private JdbcTemplate jdbcTemplate;

  private Instant now;

  @BeforeEach
  void reset() {
    jdbcTemplate.execute(
        "TRUNCATE TABLE outbox_events, selection_results, selections, markets, matches, leagues"
            + " RESTART IDENTITY CASCADE");
    now = BASE.plusSeconds(5400L * MINUTE_SEQUENCE.getAndIncrement());
    CLOCK.set(now);
  }

  private Map<String, Object> claims() {
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", READER);
    claims.put("sub", READER);
    claims.put("aud", AUDIENCE);
    claims.put("iat", CLOCK.instant().getEpochSecond());
    claims.put("exp", CLOCK.instant().getEpochSecond() + 60);
    claims.put("jti", UUID.randomUUID().toString());
    claims.put("scope", "SNAPSHOT_READER");
    return claims;
  }

  private static Map<String, Object> jwsHeader() {
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("alg", "RS256");
    header.put("typ", "JWT");
    header.put("kid", KID);
    return header;
  }

  private String validToken() {
    return JwtTestSupport.token(KEYS.getPrivate(), jwsHeader(), claims());
  }

  private static String bearer(String token) {
    return "Bearer " + token;
  }

  private String createFixture() {
    scheduler.tick();
    return fixtureSchedule.seriesIdFor(fixtureSchedule.nextKickoff(now));
  }

  private int outboxCount() {
    return java.util.Objects.requireNonNull(
        jdbcTemplate.queryForObject("SELECT count(*) FROM outbox_events", Integer.class));
  }

  @Test
  @DisplayName("GET active and snapshot return the exact read-only payload without mutating state")
  void returnsReadOnlySnapshotPayloads() throws Exception {
    String seriesId = createFixture();
    int outboxBefore = outboxCount();

    MvcResult activeResult =
        mockMvc
            .perform(
                get("/v1/matches/active")
                    .header("Authorization", bearer(validToken()))
                    .header("X-Correlation-Id", "corr-test-1"))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(header().string("X-Correlation-Id", "corr-test-1"))
            .andExpect(header().string("RateLimit-Limit", Integer.toString(RATE_LIMIT_PER_MINUTE)))
            .andExpect(
                header().string("RateLimit-Remaining", Integer.toString(RATE_LIMIT_PER_MINUTE - 1)))
            .andExpect(header().string("RateLimit-Reset", "60"))
            .andReturn();

    var activeJson = MAPPER.readTree(activeResult.getResponse().getContentAsString());
    assertThat(activeJson.properties().stream().map(Map.Entry::getKey).toList())
        .containsExactlyInAnyOrder(
            "generatedAt", "items", "page", "pageSize", "totalItems", "totalPages");
    assertThat(activeJson.get("generatedAt").stringValue()).isEqualTo(now.toString());
    assertThat(activeJson.get("page").intValue()).isZero();
    assertThat(activeJson.get("pageSize").intValue()).isEqualTo(20);
    assertThat(activeJson.get("totalItems").longValue()).isEqualTo(1L);
    assertThat(activeJson.get("totalPages").intValue()).isEqualTo(1);
    var item = activeJson.get("items").get(0);
    assertThat(item.get("seriesId").stringValue()).isEqualTo(seriesId);
    assertThat(item.get("competitionId").stringValue()).isEqualTo("virtual-league-s1");
    assertThat(item.get("competitionName").stringValue())
        .isEqualTo("Virtual Soccer League — Slice 1");
    assertThat(item.get("lastSequenceNumber").longValue()).isEqualTo(2L);
    assertThat(item.get("kickoffAt").stringValue()).isEqualTo(now.plusSeconds(90 * 60).toString());
    var market = item.get("markets").get(0);
    assertThat(market.get("marketId").stringValue()).isEqualTo("1X2");
    assertThat(market.get("name").stringValue()).isEqualTo("Match Result (1X2)");
    assertThat(market.get("status").stringValue()).isEqualTo("OPEN");
    assertThat(market.get("selections").size()).isEqualTo(3);
    assertThat(market.get("selections").get(0).get("selectionCode").stringValue())
        .isEqualTo("HOME");
    assertThat(market.get("selections").get(0).get("odds").isString()).isTrue();
    assertThat(market.get("selections").get(0).get("odds").stringValue())
        .matches("^(?:[1-9][0-9]*)(?:\\.[0-9]{1,4})?$");
    assertThat(market.get("selections").get(0).get("oddsVersion").longValue()).isEqualTo(1L);
    assertThat(market.get("selections").get(0).has("result")).isFalse();

    MvcResult singleResult =
        mockMvc
            .perform(
                get("/v1/matches/{seriesId}/snapshot", seriesId)
                    .header("Authorization", bearer(validToken())))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(
                header().string("X-Correlation-Id", matchesPattern("^[A-Za-z0-9._-]{1,128}$")))
            .andExpect(header().string("RateLimit-Limit", Integer.toString(RATE_LIMIT_PER_MINUTE)))
            .andReturn();
    var snapshotJson = MAPPER.readTree(singleResult.getResponse().getContentAsString());
    assertThat(snapshotJson.properties().stream().map(Map.Entry::getKey).toList())
        .containsExactlyInAnyOrder("generatedAt", "snapshot");
    assertThat(snapshotJson.get("generatedAt").stringValue()).isEqualTo(now.toString());
    assertThat(snapshotJson.get("snapshot").get("seriesId").stringValue()).isEqualTo(seriesId);
    assertThat(snapshotJson.get("snapshot").get("lastSequenceNumber").longValue()).isEqualTo(2L);
    assertThat(snapshotJson.get("snapshot").get("markets").get(0).get("selections").size())
        .isEqualTo(3);

    assertThat(outboxCount()).isEqualTo(outboxBefore);
    assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM matches", Integer.class))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("pagination bounds and query validation return 400 VALIDATION_ERROR fieldErrors")
  void validatesPagination() throws Exception {
    createFixture();

    mockMvc
        .perform(
            get("/v1/matches/active")
                .param("page", "0")
                .param("pageSize", "1")
                .header("Authorization", bearer(validToken())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page").value(0))
        .andExpect(jsonPath("$.pageSize").value(1))
        .andExpect(jsonPath("$.totalPages").value(1))
        .andExpect(jsonPath("$.items.length()").value(1));

    mockMvc
        .perform(
            get("/v1/matches/active")
                .param("page", "1")
                .param("pageSize", "1")
                .header("Authorization", bearer(validToken())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(0));

    String token = validToken();
    mockMvc
        .perform(
            get("/v1/matches/active").param("page", "-1").header("Authorization", bearer(token)))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(header().exists("X-Correlation-Id"))
        .andExpect(jsonPath("$.type").value("https://engine.gnovoab.com/errors/validation-error"))
        .andExpect(jsonPath("$.title").value("Validation Error"))
        .andExpect(jsonPath("$.status").value(400))
        .andExpect(jsonPath("$.detail").value("Request validation failed."))
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(jsonPath("$.fieldErrors[0].field").value("page"))
        .andExpect(
            jsonPath("$.fieldErrors[0].message").value("must be greater than or equal to 0"));

    mockMvc
        .perform(
            get("/v1/matches/active")
                .param("pageSize", "101")
                .header("Authorization", bearer(validToken())))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.fieldErrors[0].field").value("pageSize"))
        .andExpect(jsonPath("$.fieldErrors[0].message").value("must be less than or equal to 100"));

    mockMvc
        .perform(
            get("/v1/matches/active")
                .param("page", "abc")
                .header("Authorization", bearer(validToken())))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.fieldErrors[0].field").value("page"))
        .andExpect(jsonPath("$.fieldErrors[0].message").value("must be a valid integer"));

    mockMvc
        .perform(
            get("/v1/matches/active")
                .param("pageSize", "0")
                .header("Authorization", bearer(validToken())))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.fieldErrors[0].field").value("pageSize"))
        .andExpect(
            jsonPath("$.fieldErrors[0].message").value("must be greater than or equal to 1"));
  }

  @Test
  @DisplayName("unknown or malformed seriesId fails closed with 404 MATCH_NOT_FOUND")
  void unknownAndMalformedSeriesReturn404() throws Exception {
    String token = validToken();
    mockMvc
        .perform(
            get("/v1/matches/{seriesId}/snapshot", "vf-unknown-999")
                .header("Authorization", bearer(token)))
        .andExpect(status().isNotFound())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(header().exists("X-Correlation-Id"))
        .andExpect(jsonPath("$.type").value("https://engine.gnovoab.com/errors/match-not-found"))
        .andExpect(jsonPath("$.title").value("Match Not Found"))
        .andExpect(jsonPath("$.status").value(404))
        .andExpect(jsonPath("$.detail").value("No snapshot exists for the requested match."))
        .andExpect(jsonPath("$.errorCode").value("MATCH_NOT_FOUND"));

    mockMvc
        .perform(
            get("/v1/matches/{seriesId}/snapshot", "a".repeat(65))
                .header("Authorization", bearer(validToken())))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("MATCH_NOT_FOUND"));

    mockMvc
        .perform(get("/v1/matches/bad$id/snapshot").header("Authorization", bearer(validToken())))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("MATCH_NOT_FOUND"));
  }

  @Test
  @DisplayName("non-GET methods on matched snapshot routes return 405 METHOD_NOT_ALLOWED")
  void rejectsMutationMethodsWith405() throws Exception {
    String seriesId = createFixture();
    int outboxBefore = outboxCount();

    mockMvc
        .perform(post("/v1/matches/active").header("Authorization", bearer(validToken())))
        .andExpect(status().isMethodNotAllowed())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.errorCode").value("METHOD_NOT_ALLOWED"));
    mockMvc
        .perform(
            put("/v1/matches/{seriesId}/snapshot", seriesId)
                .header("Authorization", bearer(validToken())))
        .andExpect(status().isMethodNotAllowed())
        .andExpect(jsonPath("$.errorCode").value("METHOD_NOT_ALLOWED"));
    mockMvc
        .perform(
            delete("/v1/matches/{seriesId}/snapshot", seriesId)
                .header("Authorization", bearer(validToken())))
        .andExpect(status().isMethodNotAllowed());

    assertThat(outboxCount()).isEqualTo(outboxBefore);
  }

  @Test
  @DisplayName("invalid/missing reader Service JWTs fail closed 401 and missing scope fails 403")
  void authenticationAndAuthorizationFailures() throws Exception {
    createFixture();

    mockMvc
        .perform(get("/v1/matches/active"))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(header().exists("X-Correlation-Id"))
        .andExpect(jsonPath("$.type").value("https://engine.gnovoab.com/errors/unauthorized"))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"))
        .andExpect(
            jsonPath("$.detail")
                .value("Missing, invalid, or expired snapshot reader authentication credentials."));

    mockMvc
        .perform(get("/v1/matches/active").header("Authorization", "Bearer not-a-token"))
        .andExpect(status().isUnauthorized());

    Map<String, Object> wrongAudience = claims();
    wrongAudience.put("aud", "casino-api");
    mockMvc
        .perform(
            get("/v1/matches/active")
                .header(
                    "Authorization",
                    bearer(JwtTestSupport.token(KEYS.getPrivate(), jwsHeader(), wrongAudience))))
        .andExpect(status().isUnauthorized());

    Map<String, Object> missingScope = claims();
    missingScope.remove("scope");
    mockMvc
        .perform(
            get("/v1/matches/active")
                .header(
                    "Authorization",
                    bearer(JwtTestSupport.token(KEYS.getPrivate(), jwsHeader(), missingScope))))
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("https://engine.gnovoab.com/errors/forbidden"))
        .andExpect(jsonPath("$.title").value("Forbidden"))
        .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));

    Map<String, Object> wrongAlgHeader = jwsHeader();
    wrongAlgHeader.put("alg", "HS256");
    mockMvc
        .perform(
            get("/v1/matches/active")
                .header(
                    "Authorization",
                    bearer(JwtTestSupport.token(KEYS.getPrivate(), wrongAlgHeader, claims()))))
        .andExpect(status().isUnauthorized());

    Map<String, Object> critHeader = jwsHeader();
    critHeader.put("crit", java.util.List.of("exp"));
    mockMvc
        .perform(
            get("/v1/matches/active")
                .header(
                    "Authorization",
                    bearer(JwtTestSupport.token(KEYS.getPrivate(), critHeader, claims()))))
        .andExpect(status().isUnauthorized());

    mockMvc
        .perform(
            get("/v1/matches/active")
                .header(
                    "Authorization",
                    bearer(JwtTestSupport.token(OTHER_KEYS.getPrivate(), jwsHeader(), claims()))))
        .andExpect(status().isUnauthorized());

    Map<String, Object> expired = claims();
    expired.put("iat", now.getEpochSecond() - 60);
    expired.put("exp", now.getEpochSecond());
    mockMvc
        .perform(
            get("/v1/matches/active")
                .header(
                    "Authorization",
                    bearer(JwtTestSupport.token(KEYS.getPrivate(), jwsHeader(), expired))))
        .andExpect(status().isUnauthorized());

    String duplicateClaims =
        "{\"iss\":\""
            + READER
            + "\",\"iss\":\""
            + READER
            + "\",\"sub\":\""
            + READER
            + "\",\"aud\":\""
            + AUDIENCE
            + "\",\"iat\":"
            + now.getEpochSecond()
            + ",\"exp\":"
            + (now.getEpochSecond() + 60)
            + ",\"jti\":\""
            + UUID.randomUUID()
            + "\",\"scope\":\"SNAPSHOT_READER\"}";
    mockMvc
        .perform(
            get("/v1/matches/active")
                .header(
                    "Authorization",
                    bearer(
                        JwtTestSupport.signRaw(
                            KEYS.getPrivate(),
                            MAPPER.writeValueAsString(jwsHeader()),
                            duplicateClaims))))
        .andExpect(status().isUnauthorized());

    // Percent-encoded route is still classified as a protected snapshot path (no bypass).
    mockMvc.perform(get("/%76%31/matches/active")).andExpect(status().is4xxClientError());
  }

  @Test
  @DisplayName("per-reader rate limit returns 429 with Retry-After and resets on the next minute")
  void rateLimitEnforcesPerReaderWindow() throws Exception {
    String token = validToken();
    for (int i = 0; i < RATE_LIMIT_PER_MINUTE; i++) {
      mockMvc
          .perform(get("/v1/matches/active").header("Authorization", bearer(token)))
          .andExpect(status().isOk());
    }
    mockMvc
        .perform(get("/v1/matches/active").header("Authorization", bearer(token)))
        .andExpect(status().isTooManyRequests())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(header().string("Retry-After", "60"))
        .andExpect(header().string("RateLimit-Limit", Integer.toString(RATE_LIMIT_PER_MINUTE)))
        .andExpect(header().string("RateLimit-Remaining", "0"))
        .andExpect(header().string("RateLimit-Reset", "60"))
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(
            jsonPath("$.type").value("https://engine.gnovoab.com/errors/rate-limit-exceeded"))
        .andExpect(jsonPath("$.title").value("Too Many Requests"))
        .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"))
        .andExpect(
            jsonPath("$.detail")
                .value("Snapshot reader rate limit exceeded. Retry after the indicated delay."));

    CLOCK.set(now.plusSeconds(60));
    mockMvc
        .perform(get("/v1/matches/active").header("Authorization", bearer(validToken())))
        .andExpect(status().isOk())
        .andExpect(
            header().string("RateLimit-Remaining", Integer.toString(RATE_LIMIT_PER_MINUTE - 1)));
  }
}
