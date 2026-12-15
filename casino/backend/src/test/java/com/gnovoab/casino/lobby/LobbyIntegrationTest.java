package com.gnovoab.casino.lobby;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.security.JwtService;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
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

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("Lobby Catalog Integration Tests (AC-SITE-1, AC-SITE-1b, board #20)")
class LobbyIntegrationTest {

  private static final List<String> ALL_GAME_IDS =
      List.of(
          "hi-low",
          "slot-classic",
          "roulette",
          "blackjack",
          "virtual-football",
          "virtual-basketball",
          "virtual-tennis",
          "virtual-baseball");

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  private final ObjectMapper objectMapper = new ObjectMapper();

  @Autowired private MockMvc mockMvc;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private JwtService jwtService;
  @Autowired private Clock clock;

  @BeforeEach
  void setUp() {
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName(
      "AC-SITE-1: unauthenticated guest receives 200 with the exact eight-item Phase 1 catalog,"
          + " every item COMING_SOON with exactly the contract fields")
  void guestReceivesFullCatalog() throws Exception {
    MvcResult result =
        mockMvc
            .perform(get("/v1/lobby/games"))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.games.length()").value(8))
            .andExpect(jsonPath("$.games[0].name").value("Hi-Lo Card Game"))
            .andExpect(jsonPath("$.games[0].category").value("CASINO_GAME"))
            .andExpect(
                jsonPath("$.games[0].description")
                    .value("Guess whether the next card is higher or lower than the current card."))
            .andExpect(jsonPath("$.games[4].category").value("VIRTUAL_SPORT"))
            .andReturn();

    JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
    assertThat(gamesField(body, "gameId")).containsExactlyElementsOf(ALL_GAME_IDS);
    assertThat(gamesField(body, "status")).containsOnly("COMING_SOON");
    assertThat(gamesField(body, "category"))
        .containsExactly(
            "CASINO_GAME",
            "CASINO_GAME",
            "CASINO_GAME",
            "CASINO_GAME",
            "VIRTUAL_SPORT",
            "VIRTUAL_SPORT",
            "VIRTUAL_SPORT",
            "VIRTUAL_SPORT");
    List<String> topLevelFields = new ArrayList<>();
    body.fieldNames().forEachRemaining(topLevelFields::add);
    assertThat(topLevelFields).containsExactly("games");

    for (JsonNode game : body.get("games")) {
      List<String> fieldNames = new ArrayList<>();
      game.fieldNames().forEachRemaining(fieldNames::add);
      assertThat(fieldNames)
          .as("catalog item fields")
          .containsExactlyInAnyOrder("gameId", "name", "category", "status", "description");
      assertThat(game.get("name").asText()).isNotBlank();
      assertThat(game.get("description").asText()).isNotBlank();
    }
  }

  @Test
  @DisplayName("AC-SITE-1b: category=CASINO_GAME returns only the four casino games")
  void casinoGameFilterReturnsOnlyCasinoGames() throws Exception {
    MvcResult result =
        mockMvc
            .perform(get("/v1/lobby/games").queryParam("category", "CASINO_GAME"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.games.length()").value(4))
            .andReturn();
    JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
    assertThat(gamesField(body, "gameId"))
        .containsExactly("hi-low", "slot-classic", "roulette", "blackjack");
    assertThat(gamesField(body, "category")).containsOnly("CASINO_GAME");
  }

  @Test
  @DisplayName("AC-SITE-1b: category=VIRTUAL_SPORT returns only the four virtual sports")
  void virtualSportFilterReturnsOnlyVirtualSports() throws Exception {
    MvcResult result =
        mockMvc
            .perform(get("/v1/lobby/games").queryParam("category", "VIRTUAL_SPORT"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.games.length()").value(4))
            .andReturn();
    JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
    assertThat(gamesField(body, "gameId"))
        .containsExactly(
            "virtual-football", "virtual-basketball", "virtual-tennis", "virtual-baseball");
    assertThat(gamesField(body, "category")).containsOnly("VIRTUAL_SPORT");
  }

  @Test
  @DisplayName("Invalid category receives canonical 400 VALIDATION_ERROR ProblemDetail")
  void invalidCategoryReceives400() throws Exception {
    mockMvc
        .perform(get("/v1/lobby/games").queryParam("category", "BOGUS-VALUE"))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("https://casino.gnovoab.com/errors/validation-error"))
        .andExpect(jsonPath("$.title").value("Validation Failed"))
        .andExpect(jsonPath("$.status").value(400))
        .andExpect(
            jsonPath("$.detail")
                .value("Query parameter 'category' must be one of CASINO_GAME or VIRTUAL_SPORT."))
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(content().string(not(org.hamcrest.Matchers.containsString("BOGUS-VALUE"))));
  }

  @Test
  @DisplayName("Lowercase category value is rejected with 400 (exact enum matching)")
  void lowercaseCategoryReceives400() throws Exception {
    mockMvc
        .perform(get("/v1/lobby/games").queryParam("category", "casino_game"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
  }

  @Test
  @DisplayName("Authenticated ACTIVE player still receives 200 and the full catalog")
  void authenticatedPlayerReceivesCatalog() throws Exception {
    Player player = saveActivePlayer();
    String accessToken = jwtService.issueAccessToken(player.getId(), player.getUsername());

    MvcResult result =
        mockMvc
            .perform(
                get("/v1/lobby/games").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
            .andExpect(status().isOk())
            .andReturn();
    JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
    assertThat(gamesField(body, "gameId")).containsExactlyElementsOf(ALL_GAME_IDS);
  }

  @Test
  @DisplayName(
      "Garbage Bearer token on the public route is ignored (existing public-route semantics):"
          + " 200, never 401")
  void garbageBearerTokenIsIgnoredOnPublicRoute() throws Exception {
    mockMvc
        .perform(
            get("/v1/lobby/games").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-real-token"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.games.length()").value(8));
  }

  @Test
  @DisplayName("Neighboring protected route still denies unauthenticated requests with 401")
  void neighboringProtectedRouteStillRequiresAuthentication() throws Exception {
    mockMvc
        .perform(get("/v1/players/me"))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
  }

  @Test
  @DisplayName("Permit is narrow: POST /v1/lobby/games without authentication receives 401")
  void postToLobbyWithoutAuthenticationReceives401() throws Exception {
    mockMvc
        .perform(post("/v1/lobby/games"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
  }

  @Test
  @DisplayName("OpenAPI /v3/api-docs documents GET /v1/lobby/games as public listLobbyGames")
  void openApiDocsIncludeLobbyEndpoint() throws Exception {
    mockMvc
        .perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.paths['/v1/lobby/games'].get.operationId").value("listLobbyGames"))
        .andExpect(jsonPath("$.components.schemas.GameCatalogResponse").exists())
        .andExpect(jsonPath("$.components.schemas.GameCatalogItem.properties.gameId").exists())
        .andExpect(jsonPath("$.paths['/v1/lobby/games'].get.parameters[0].name").value("category"));
  }

  private static List<String> gamesField(JsonNode body, String field) {
    List<String> values = new ArrayList<>();
    body.get("games").forEach(game -> values.add(game.get(field).asText()));
    return values;
  }

  private Player saveActivePlayer() {
    Player player =
        new Player(
            UUID.randomUUID(),
            "Jane",
            "Doe",
            LocalDate.of(1990, 5, 15),
            "10 Downing St",
            "London",
            "SW1A 2AA",
            "GB",
            "lobby@example.com",
            "lobby_user",
            "$2a$10$dummyhashfortestingonly123456789012345678901234567890",
            PlayerStatus.ACTIVE,
            clock.instant());
    return playerRepository.saveAndFlush(player);
  }
}
