package com.gnovoab.casino.player;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.player.compliance.GamstopOutcome;
import com.gnovoab.casino.player.compliance.GamstopPort;
import com.gnovoab.casino.player.domain.ComplianceCheckType;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.domain.RefreshToken;
import com.gnovoab.casino.player.domain.SelfExclusion;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.shared.security.CookieAuthCsrfFilter;
import com.gnovoab.casino.shared.security.CorsProperties;
import com.gnovoab.casino.shared.security.RefreshCookieSupport;
import com.gnovoab.casino.shared.web.AccountLoginRateLimiter;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Accounts BDD scenarios ({@code casino/specs/features}) that need the whole application: accounts
 * are created and signed in through the public API, and only the GAMSTOP port is substituted so its
 * answer can change between registration and sign-in.
 */
@SpringBootTest(properties = {"casino.rate-limit.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@Import(AccountsScenarioIntegrationTest.ClockTestConfig.class)
@DisplayName("Accounts scenario integration tests (register, sign in, profile, self-exclude)")
class AccountsScenarioIntegrationTest {

  private static final Instant BASE = Instant.parse("2026-12-11T12:00:00Z");
  private static final String PASSWORD = "StrongPass123!";
  private static final String WRONG_PASSWORD = "WrongPass123!";

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  private final ObjectMapper objectMapper = new ObjectMapper();

  @Autowired private MockMvc mockMvc;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private WalletRepository walletRepository;
  @Autowired private RefreshTokenRepository refreshTokenRepository;
  @Autowired private SelfExclusionRepository selfExclusionRepository;
  @Autowired private ComplianceAuditLogRepository complianceAuditLogRepository;
  @Autowired private AccountLoginRateLimiter accountLoginRateLimiter;
  @Autowired private SelfExclusionExpiryIntegrationTest.MutableClock mutableClock;

  @MockitoBean
  @SuppressWarnings("NullAway.Init")
  private GamstopPort gamstopPort;

  @MockitoSpyBean
  @SuppressWarnings("NullAway.Init")
  private PasswordEncoder passwordEncoder;

  @BeforeEach
  void setUp() {
    mutableClock.setInstant(BASE);
    accountLoginRateLimiter.reset();
    complianceAuditLogRepository.deleteAll();
    selfExclusionRepository.deleteAll();
    refreshTokenRepository.deleteAll();
    walletRepository.deleteAll();
    playerRepository.deleteAll();
    gamstopAnswers(GamstopOutcome.NOT_EXCLUDED);
  }

  @ParameterizedTest(name = "GAMSTOP answers {0}")
  @EnumSource(
      value = GamstopOutcome.class,
      names = {"NOT_EXCLUDED", "PREVIOUSLY_EXCLUDED"})
  @DisplayName(
      "BDD-REG-02: an eligible applicant gets an ACTIVE account, an empty wallet and an audited"
          + " GAMSTOP outcome")
  void eligibleApplicantGetsActiveAccountWithEmptyWallet(GamstopOutcome outcome) throws Exception {
    gamstopAnswers(outcome);

    JsonNode body = register("Jane", "eligible_player");

    assertThat(body.get("status").asText()).isEqualTo("ACTIVE");
    assertThat(body.has("password")).isFalse();
    assertThat(body.has("passwordHash")).isFalse();
    UUID playerId = UUID.fromString(body.get("playerId").asText());
    assertThat(walletRepository.findByPlayerId(playerId).orElseThrow().getBalance())
        .isEqualByComparingTo(BigDecimal.ZERO);
    assertThat(complianceAuditLogRepository.findAll())
        .singleElement()
        .satisfies(log -> {
          assertThat(log.getCheckType()).isEqualTo(ComplianceCheckType.GAMSTOP);
          assertThat(log.getOutcome().name()).isEqualTo(outcome.name());
          assertThat(log.getPlayerId()).isEqualTo(playerId);
        });
  }

  @Test
  @DisplayName(
      "BDD-AUTH-03: unknown identifier and wrong password get the identical 401 body and both"
          + " compare a password hash")
  void failedSignInDoesNotRevealWhetherAccountExists() throws Exception {
    register("Jane", "known_player");
    clearInvocations(passwordEncoder);

    JsonNode unknown = failedLoginBody("nobody_here");
    JsonNode wrongPassword = failedLoginBody("known_player");

    assertThat(unknown.get("errorCode").asText()).isEqualTo("INVALID_CREDENTIALS");
    assertThat(wrongPassword).isEqualTo(unknown);
    ArgumentCaptor<String> hashes = ArgumentCaptor.forClass(String.class);
    verify(passwordEncoder, times(2)).matches(eq(WRONG_PASSWORD), hashes.capture());
    assertThat(hashes.getAllValues())
        .doesNotHaveDuplicates()
        .allSatisfy(hash -> assertThat(hash).startsWith("$2"));
  }

  @Test
  @DisplayName(
      "BDD-AUTH-04: the 5th wrong password locks the account until exactly 15 minutes have passed")
  void lockoutEndsAfterFifteenMinutes() throws Exception {
    register("Jane", "locked_player");
    for (int i = 0; i < 5; i++) {
      failedLoginBody("locked_player");
    }

    assertLoginStatus("locked_player", 423);
    mutableClock.setInstant(BASE.plus(Duration.ofMinutes(15)).minusSeconds(1));
    assertLoginStatus("locked_player", 423);
    mutableClock.setInstant(BASE.plus(Duration.ofMinutes(15)));
    assertLoginStatus("locked_player", 200);
  }

  @Test
  @DisplayName(
      "BDD-AUTH-07: a new GAMSTOP exclusion at sign-in excludes the player and revokes every live"
          + " session")
  void newGamstopExclusionEndsEverySession() throws Exception {
    UUID playerId = UUID.fromString(register("Jane", "live_player").get("playerId").asText());
    // Each session refreshes successfully first, so the 401s below come from the exclusion.
    Session first = refresh(login("live_player"));
    Session second = refresh(login("live_player"));
    gamstopAnswers(GamstopOutcome.EXCLUDED);

    accountLoginRateLimiter.reset();
    mockMvc
        .perform(loginRequest("live_player", PASSWORD))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("GAMSTOP_EXCLUDED"));

    assertThat(playerRepository.findById(playerId))
        .map(Player::getStatus)
        .contains(PlayerStatus.SELF_EXCLUDED);
    assertThat(refreshTokenRepository.findAllByPlayerId(playerId))
        .hasSize(4)
        .allMatch(RefreshToken::isRevoked);
    for (Session session : new Session[] {first, second}) {
      mockMvc.perform(refreshRequest(session)).andExpect(status().isUnauthorized());
    }
  }

  @Test
  @DisplayName(
      "AC-SITE-2 / BDD-PROF-01 (API part): two players each read only their own profile, including"
          + " after switching user")
  void playersSeeOnlyTheirOwnProfile() throws Exception {
    String aliceId = register("Alice", "alice_player").get("playerId").asText();
    String bobId = register("Robert", "bob_player").get("playerId").asText();

    Session alice = login("alice_player");
    assertOwnProfile(alice, aliceId, "alice_player", "Alice");
    Session bob = login("bob_player");
    assertOwnProfile(bob, bobId, "bob_player", "Robert");
    assertOwnProfile(alice, aliceId, "alice_player", "Alice");

    // A client-supplied player id must not select somebody else's profile.
    mockMvc
        .perform(authorized(get("/v1/players/me").param("playerId", aliceId), bob))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.playerId").value(bobId));
  }

  @Test
  @DisplayName(
      "BDD-PROF-04 / BDD-SX-01 (API part): after self-excluding, the old token cannot read the"
          + " profile, sign-in is refused and other players are unaffected")
  void selfExclusionBlocksTheOldTokenAndSignIn() throws Exception {
    String playerId = register("Jane", "leaving_player").get("playerId").asText();
    String otherId = register("Robert", "staying_player").get("playerId").asText();
    Session leaving = login("leaving_player");
    Session staying = login("staying_player");
    assertOwnProfile(leaving, playerId, "leaving_player", "Jane");

    selfExclude(leaving);

    mockMvc
        .perform(authorized(get("/v1/players/me"), leaving))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"))
        .andExpect(jsonPath("$.email").doesNotExist());
    accountLoginRateLimiter.reset();
    mockMvc
        .perform(loginRequest("leaving_player", PASSWORD))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));
    assertOwnProfile(staying, otherId, "staying_player", "Robert");
  }

  /**
   * AC-SE-1 makes the excluded player's old token a 403 on every call, so BDD-SX-06 as written (404
   * or 405 for an excluded player) is not what is asserted here; only the unchanged record is.
   */
  @Test
  @DisplayName(
      "AC-SE-7 / AC-SE-1: PATCH, PUT and DELETE by an excluded player get 403 and the"
          + " exclusion record is unchanged")
  void excludedPlayerCannotChangeTheExclusion() throws Exception {
    register("Jane", "excluded_player");
    Session session = login("excluded_player");
    selfExclude(session);
    SelfExclusion before = selfExclusionRepository.findAll().getFirst();

    String path = "/v1/players/me/self-exclusions";
    mockMvc
        .perform(authorized(patch(path), session))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));
    mockMvc
        .perform(authorized(put(path), session))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));
    mockMvc
        .perform(authorized(delete(path), session))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));

    assertThat(selfExclusionRepository.findAll())
        .singleElement()
        .satisfies(after -> {
          assertThat(after.isActive()).isTrue();
          assertThat(after.getDuration()).isEqualTo(before.getDuration());
          assertThat(after.getExpiresAt()).isEqualTo(before.getExpiresAt());
        });
  }

  private void gamstopAnswers(GamstopOutcome outcome) {
    when(gamstopPort.check(any())).thenReturn(outcome);
  }

  /** Registers an adult; a distinct first name keeps each player's identity hash distinct. */
  private JsonNode register(String firstName, String username) throws Exception {
    String payload =
        """
        {
          "firstName": "%s",
          "lastName": "Doe",
          "dateOfBirth": "1992-05-14",
          "addressLine1": "10 Downing Street",
          "city": "London",
          "postcode": "SW1A 2AA",
          "country": "GB",
          "email": "%s@example.com",
          "username": "%s",
          "password": "%s"
        }
        """
            .formatted(firstName, username, username, PASSWORD);
    MvcResult result =
        mockMvc
            .perform(
                post("/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(payload))
            .andExpect(status().isCreated())
            .andReturn();
    return objectMapper.readTree(result.getResponse().getContentAsString());
  }

  private static MockHttpServletRequestBuilder loginRequest(String identifier, String password) {
    return post("/v1/auth/login")
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"identifier\":\"" + identifier + "\",\"password\":\"" + password + "\"}");
  }

  private Session login(String username) throws Exception {
    accountLoginRateLimiter.reset();
    MvcResult result =
        mockMvc.perform(loginRequest(username, PASSWORD)).andExpect(status().isOk()).andReturn();
    return sessionFrom(result);
  }

  /** Refreshes a live session and returns it with the new access token and rotated cookie. */
  private Session refresh(Session session) throws Exception {
    MvcResult result =
        mockMvc.perform(refreshRequest(session)).andExpect(status().isOk()).andReturn();
    return sessionFrom(result);
  }

  private Session sessionFrom(MvcResult result) throws Exception {
    JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
    Cookie cookie =
        Objects.requireNonNull(result.getResponse().getCookie(RefreshCookieSupport.COOKIE_NAME));
    return new Session(body.get("accessToken").asText(), cookie.getValue());
  }

  private JsonNode failedLoginBody(String identifier) throws Exception {
    accountLoginRateLimiter.reset();
    MvcResult result =
        mockMvc
            .perform(loginRequest(identifier, WRONG_PASSWORD))
            .andExpect(status().isUnauthorized())
            .andReturn();
    return objectMapper.readTree(result.getResponse().getContentAsString());
  }

  private void assertLoginStatus(String username, int expected) throws Exception {
    accountLoginRateLimiter.reset();
    mockMvc.perform(loginRequest(username, PASSWORD)).andExpect(status().is(expected));
  }

  private static MockHttpServletRequestBuilder refreshRequest(Session session) {
    return post("/v1/auth/refresh")
        .header(HttpHeaders.ORIGIN, CorsProperties.DEFAULT_ALLOWED_ORIGIN)
        .header(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, CookieAuthCsrfFilter.EXPECTED_CLIENT_VALUE)
        .cookie(new Cookie(RefreshCookieSupport.COOKIE_NAME, session.refreshToken()));
  }

  private static MockHttpServletRequestBuilder authorized(
      MockHttpServletRequestBuilder request, Session session) {
    return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken());
  }

  private void assertOwnProfile(Session session, String playerId, String username, String firstName)
      throws Exception {
    mockMvc
        .perform(authorized(get("/v1/players/me"), session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.playerId").value(playerId))
        .andExpect(jsonPath("$.username").value(username))
        .andExpect(jsonPath("$.email").value(username + "@example.com"))
        .andExpect(jsonPath("$.firstName").value(firstName));
  }

  private void selfExclude(Session session) throws Exception {
    mockMvc
        .perform(
            authorized(post("/v1/players/me/self-exclusions"), session)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"duration\":\"SIX_MONTHS\",\"currentPassword\":\"" + PASSWORD + "\"}"))
        .andExpect(status().isCreated());
  }

  private record Session(String accessToken, String refreshToken) {}

  @TestConfiguration
  static class ClockTestConfig {
    @Bean
    @Primary
    SelfExclusionExpiryIntegrationTest.MutableClock accountsClock() {
      return new SelfExclusionExpiryIntegrationTest.MutableClock(BASE);
    }
  }
}
