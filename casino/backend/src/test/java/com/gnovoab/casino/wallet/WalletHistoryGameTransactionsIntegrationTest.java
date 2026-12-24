package com.gnovoab.casino.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.ComplianceAuditLogRepository;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.player.repository.RefreshTokenRepository;
import com.gnovoab.casino.player.repository.SelfExclusionRepository;
import com.gnovoab.casino.shared.security.InternalSecurityTestTokens;
import com.gnovoab.casino.shared.security.JwtService;
import com.gnovoab.casino.wallet.domain.LedgerEntry;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.IdempotencyRecordRepository;
import com.gnovoab.casino.wallet.repository.LedgerEntryRepository;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import java.math.BigDecimal;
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
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {"casino.rate-limit.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@Import(InternalWalletTestSupport.ClockConfig.class)
@DisplayName("Wallet Transaction History Integration Tests (AC-WG-10, AC-WAL-6/7/8)")
class WalletHistoryGameTransactionsIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void registerProperties(DynamicPropertyRegistry registry) {
    InternalWalletTestSupport.registerServiceProperties(registry);
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private WalletRepository walletRepository;
  @Autowired private LedgerEntryRepository ledgerEntryRepository;
  @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;
  @Autowired private SelfExclusionRepository selfExclusionRepository;
  @Autowired private RefreshTokenRepository refreshTokenRepository;
  @Autowired private ComplianceAuditLogRepository complianceAuditLogRepository;
  @Autowired private JwtService jwtService;
  @Autowired private Clock clock;

  private final ObjectMapper objectMapper = new ObjectMapper();

  @BeforeEach
  void setUp() {
    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE);
    clean();
  }

  @Test
  @DisplayName("AC-WG-10: history returns all 4 types newest-first with game metadata and filters")
  void historyReturnsAndFiltersAllTypes() throws Exception {
    Player player = savePlayer();
    Wallet wallet = walletRepository.findByPlayerId(player.getId()).orElseThrow();
    String token = jwtService.issueAccessToken(player.getId(), player.getUsername());

    // t+0s deposit 10.00, t+1s deposit 20.00
    mockMvc
        .perform(
            post("/v1/wallets/me/deposits")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", "deposit-hist-0001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":10.00}"))
        .andExpect(status().isOk());
    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE.plusSeconds(1));
    mockMvc
        .perform(
            post("/v1/wallets/me/deposits")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", "deposit-hist-0002")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":20.00}"))
        .andExpect(status().isOk());

    // t+2s WAGER 2.50, t+3s PAYOUT 12.50
    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE.plusSeconds(2));
    mockMvc
        .perform(
            internalMutation(player.getId(), "wagers", "wager:round-hist", "2.50", "round-hist"))
        .andExpect(status().isOk());
    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE.plusSeconds(3));
    mockMvc
        .perform(
            internalMutation(player.getId(), "payouts", "payout:round-hist", "12.50", "round-hist"))
        .andExpect(status().isOk());

    // t+4s WITHDRAWAL 5.00 (direct ledger write since withdrawal endpoint is out of Slice 0 scope)
    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE.plusSeconds(4));
    Wallet current = walletRepository.findById(wallet.getId()).orElseThrow();
    current.applyDebit(new BigDecimal("5.00"), InternalWalletTestSupport.CLOCK.instant());
    walletRepository.saveAndFlush(current);
    ledgerEntryRepository.saveAndFlush(
        new LedgerEntry(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WITHDRAWAL,
            new BigDecimal("5.00"),
            current.getBalance(),
            "withdraw-hist-01",
            null,
            null,
            InternalWalletTestSupport.CLOCK.instant()));

    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE.plusSeconds(5));
    MvcResult unfiltered =
        mockMvc
            .perform(
                get("/v1/wallets/me/transactions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.page").value(0))
            .andExpect(jsonPath("$.pageSize").value(20))
            .andExpect(jsonPath("$.totalItems").value(5))
            .andExpect(jsonPath("$.totalPages").value(1))
            .andExpect(jsonPath("$.items.length()").value(5))
            .andReturn();

    JsonNode items =
        objectMapper.readTree(unfiltered.getResponse().getContentAsString()).get("items");
    List<String> types = new ArrayList<>();
    for (JsonNode item : items) {
      types.add(item.get("type").asText());
    }
    assertThat(types).containsExactly("WITHDRAWAL", "PAYOUT", "WAGER", "DEPOSIT", "DEPOSIT");
    // WAGER/PAYOUT at index 2/1 carry gameId + externalReferenceId; others null.
    assertThat(items.get(2).get("gameId").asText()).isEqualTo("classic-3reel");
    assertThat(items.get(2).get("externalReferenceId").asText()).isEqualTo("round-hist");
    assertThat(items.get(1).get("gameId").asText()).isEqualTo("classic-3reel");
    assertThat(items.get(1).get("externalReferenceId").asText()).isEqualTo("round-hist");
    for (int index : new int[] {0, 3, 4}) {
      assertThat(items.get(index).get("gameId").isNull()).isTrue();
      assertThat(items.get(index).get("externalReferenceId").isNull()).isTrue();
    }

    // Filtered queries.
    assertThat(historyTypes(token, "?type=WAGER")).containsExactly("WAGER");
    assertThat(historyTypes(token, "?type=PAYOUT")).containsExactly("PAYOUT");
    assertThat(historyTypes(token, "?type=WITHDRAWAL")).containsExactly("WITHDRAWAL");
    assertThat(historyTypes(token, "?type=DEPOSIT")).containsExactly("DEPOSIT", "DEPOSIT");
    mockMvc
        .perform(
            get("/v1/wallets/me/transactions")
                .param("type", "WAGER")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalItems").value(1))
        .andExpect(jsonPath("$.totalPages").value(1))
        .andExpect(jsonPath("$.items[0].gameId").value("classic-3reel"))
        .andExpect(jsonPath("$.items[0].externalReferenceId").value("round-hist"));

    // Pagination: page 1, size 2 -> items 2..3 (WAGER, DEPOSIT), totalPages 3.
    MvcResult paged =
        mockMvc
            .perform(
                get("/v1/wallets/me/transactions")
                    .param("page", "1")
                    .param("pageSize", "2")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.page").value(1))
            .andExpect(jsonPath("$.pageSize").value(2))
            .andExpect(jsonPath("$.totalItems").value(5))
            .andExpect(jsonPath("$.totalPages").value(3))
            .andExpect(jsonPath("$.items.length()").value(2))
            .andReturn();
    JsonNode pagedItems =
        objectMapper.readTree(paged.getResponse().getContentAsString()).get("items");
    assertThat(pagedItems.get(0).get("type").asText()).isEqualTo("WAGER");
    assertThat(pagedItems.get(1).get("type").asText()).isEqualTo("DEPOSIT");

    // Inclusive UTC range t+1s..t+3s -> DEPOSIT(2nd), WAGER, PAYOUT.
    String from = InternalWalletTestSupport.BASE.plusSeconds(1).toString();
    String to = InternalWalletTestSupport.BASE.plusSeconds(3).toString();
    mockMvc
        .perform(
            get("/v1/wallets/me/transactions")
                .param("from", from)
                .param("to", to)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalItems").value(3))
        .andExpect(jsonPath("$.items[0].type").value("PAYOUT"))
        .andExpect(jsonPath("$.items[2].type").value("DEPOSIT"));

    // from > to -> 400 INVALID_DATE_RANGE.
    mockMvc
        .perform(
            get("/v1/wallets/me/transactions")
                .param("from", to)
                .param("to", from)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errorCode").value("INVALID_DATE_RANGE"));

    // Invalid pagination/type -> 400 VALIDATION_ERROR.
    for (String[] pair :
        new String[][] {
          {"page", "-1"}, {"pageSize", "0"}, {"pageSize", "101"}, {"type", "BOGUS"}
        }) {
      mockMvc
          .perform(
              get("/v1/wallets/me/transactions")
                  .param(pair[0], pair[1])
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    // Unauthenticated -> 401.
    mockMvc.perform(get("/v1/wallets/me/transactions")).andExpect(status().isUnauthorized());

    // SELF_EXCLUDED player -> 403 SELF_EXCLUDED with ClearCookie.
    Player excluded = playerRepository.findById(player.getId()).orElseThrow();
    excluded.setStatus(PlayerStatus.SELF_EXCLUDED);
    playerRepository.saveAndFlush(excluded);
    mockMvc
        .perform(
            get("/v1/wallets/me/transactions").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isForbidden())
        .andExpect(
            header()
                .string(HttpHeaders.SET_COOKIE, org.hamcrest.Matchers.containsString("Max-Age=0")))
        .andExpect(jsonPath("$.errorCode").value("SELF_EXCLUDED"));
  }

  @Test
  @DisplayName("REFUND history entry is filterable, includes game metadata, and hides refundReason")
  void refundHistoryVisibleAndFilterable() throws Exception {
    Player player = savePlayer();
    Wallet wallet = walletRepository.findByPlayerId(player.getId()).orElseThrow();
    String token = jwtService.issueAccessToken(player.getId(), player.getUsername());
    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE.plusSeconds(1));
    mockMvc
        .perform(
            internalMutation(
                player.getId(), "wagers", "wager:round-refund", "2.50", "round-refund"))
        .andExpect(status().isOk());
    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE.plusSeconds(2));
    mockMvc
        .perform(
            post("/v1/internal/wallets/" + player.getId() + "/refunds")
                .header(
                    HttpHeaders.AUTHORIZATION,
                    "Bearer "
                        + InternalSecurityTestTokens.validServiceToken(
                            InternalWalletTestSupport.CLOCK.instant()))
                .header("Idempotency-Key", "refund:round-refund")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-refund\",\"reason\":\"VOID\"}"))
        .andExpect(status().isOk());

    mockMvc
        .perform(
            get("/v1/wallets/me/transactions")
                .param("type", "REFUND")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalItems").value(1))
        .andExpect(jsonPath("$.items[0].type").value("REFUND"))
        .andExpect(jsonPath("$.items[0].amount").value(2.50))
        .andExpect(jsonPath("$.items[0].balanceAfter").value(100.00))
        .andExpect(jsonPath("$.items[0].gameId").value("classic-3reel"))
        .andExpect(jsonPath("$.items[0].externalReferenceId").value("round-refund"))
        .andExpect(jsonPath("$.items[0].refundReason").doesNotExist());
    assertThat(walletRepository.findById(wallet.getId()).orElseThrow().getBalance())
        .isEqualByComparingTo("100.00");
  }

  @Test
  @DisplayName("History with equal timestamps pages by id descending with no repeats or gaps")
  void equalTimestampsPageStablyById() throws Exception {
    Player player = savePlayer();
    Wallet wallet = walletRepository.findByPlayerId(player.getId()).orElseThrow();
    String token = jwtService.issueAccessToken(player.getId(), player.getUsername());

    // Inserted in ascending id order, the opposite of the expected response order.
    List<String> ids = new ArrayList<>();
    for (int index = 1; index <= 5; index++) {
      UUID id = UUID.fromString("00000000-0000-0000-0000-00000000000" + index);
      ledgerEntryRepository.saveAndFlush(
          new LedgerEntry(
              id,
              wallet.getId(),
              TransactionType.DEPOSIT,
              new BigDecimal("1.00"),
              new BigDecimal("100.00"),
              "deposit-same-time-" + index,
              null,
              null,
              InternalWalletTestSupport.BASE));
      ids.add(id.toString());
    }

    List<String> paged = new ArrayList<>();
    for (int page = 0; page < 3; page++) {
      MvcResult result =
          mockMvc
              .perform(
                  get("/v1/wallets/me/transactions")
                      .param("page", Integer.toString(page))
                      .param("pageSize", "2")
                      .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
              .andExpect(status().isOk())
              .andReturn();
      JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
      for (JsonNode item : body.get("items")) {
        paged.add(item.get("transactionId").asText());
      }
    }

    assertThat(paged).containsExactlyElementsOf(ids.reversed());
  }

  private List<String> historyTypes(String token, String query) throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                get("/v1/wallets/me/transactions" + query)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
            .andExpect(status().isOk())
            .andReturn();
    JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
    List<String> types = new ArrayList<>();
    for (JsonNode item : body.get("items")) {
      types.add(item.get("type").asText());
    }
    return types;
  }

  private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
      internalMutation(UUID playerId, String action, String key, String amount, String extRef) {
    return post("/v1/internal/wallets/" + playerId + "/" + action)
        .header(
            HttpHeaders.AUTHORIZATION,
            "Bearer "
                + InternalSecurityTestTokens.validServiceToken(
                    InternalWalletTestSupport.CLOCK.instant()))
        .header("Idempotency-Key", key)
        .contentType(MediaType.APPLICATION_JSON)
        .content(
            "{\"amount\":"
                + amount
                + ",\"gameId\":\"classic-3reel\",\"externalReferenceId\":\""
                + extRef
                + "\"}");
  }

  private Player savePlayer() {
    UUID id = UUID.randomUUID();
    Player player =
        playerRepository.saveAndFlush(
            new Player(
                id,
                "Jane",
                "Doe",
                LocalDate.of(1992, 5, 14),
                "10 Downing Street",
                "London",
                "SW1A 2AA",
                "GB",
                "history-" + id + "@example.com",
                "history_" + id.toString().substring(0, 8),
                "$2a$10$hash",
                PlayerStatus.ACTIVE,
                clock.instant()));
    walletRepository.saveAndFlush(
        new Wallet(
            UUID.randomUUID(),
            player.getId(),
            new BigDecimal("100.00"),
            Wallet.CURRENCY_PLAY,
            clock.instant()));
    return player;
  }

  private void clean() {
    idempotencyRecordRepository.deleteAll();
    ledgerEntryRepository.deleteAll();
    walletRepository.deleteAll();
    complianceAuditLogRepository.deleteAll();
    refreshTokenRepository.deleteAll();
    selfExclusionRepository.deleteAll();
    playerRepository.deleteAll();
  }
}
