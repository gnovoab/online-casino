package com.gnovoab.casino.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.security.InternalSecurityTestTokens;
import com.gnovoab.casino.wallet.domain.LedgerEntry;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.repository.IdempotencyRecordRepository;
import com.gnovoab.casino.wallet.repository.LedgerEntryRepository;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import com.gnovoab.casino.wallet.service.WalletService;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {"casino.rate-limit.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@Import(InternalWalletTestSupport.ClockConfig.class)
@DisplayName(
    "REFUND/PAYOUT Unique-Violation Deterministic Re-Resolution Integration Tests (ADR-007 D2)")
class InternalRefundUniqueViolationIntegrationTest {

  private static final String GAME_ID = "virtual-football";

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void registerProperties(DynamicPropertyRegistry registry) {
    InternalWalletTestSupport.registerServiceProperties(registry);
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private WalletService walletService;
  @Autowired private PlayerRepository playerRepository;
  @Autowired private WalletRepository walletRepository;
  @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private Clock clock;
  @Autowired private MeterRegistry meterRegistry;

  @MockitoSpyBean
  @SuppressWarnings("NullAway.Init")
  private LedgerEntryRepository ledgerEntryRepository;

  @BeforeEach
  void setUp() {
    InternalWalletTestSupport.CLOCK.setInstant(InternalWalletTestSupport.BASE);
    idempotencyRecordRepository.deleteAll();
    ledgerEntryRepository.deleteAll();
    walletRepository.deleteAll();
    playerRepository.deleteAll();
  }

  @Test
  @DisplayName(
      "REFUND unique violation with existing REFUND row resolves 409 EXTERNAL_REFERENCE_CONFLICT")
  void refundUniqueViolationSameType() throws Exception {
    Fixture fixture = fixtureWithWager("round-race-refund-same");
    insertSettlement(fixture.walletId(), "round-race-refund-same", "REFUND", "5.00", "VOID");
    doReturn(Optional.empty())
        .when(ledgerEntryRepository)
        .findByWalletIdAndExternalReferenceIdAndType(
            fixture.walletId(), "round-race-refund-same", TransactionType.REFUND);
    doThrow(new DataIntegrityViolationException("duplicate settlement"))
        .when(ledgerEntryRepository)
        .saveAndFlush(any(LedgerEntry.class));

    mockMvc
        .perform(
            mutate(
                fixture.playerId(),
                "refunds",
                "refund:round-race-refund-same",
                "{\"amount\":5.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"round-race-refund-same\",\"reason\":\"VOID\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("EXTERNAL_REFERENCE_CONFLICT"));
    assertThat(walletRepository.findByPlayerId(fixture.playerId()).orElseThrow().getBalance())
        .isEqualByComparingTo("95.00");
  }

  @Test
  @DisplayName("REFUND unique violation with existing PAYOUT row resolves 409 SETTLEMENT_CONFLICT")
  void refundUniqueViolationOtherType() throws Exception {
    Fixture fixture = fixtureWithWager("round-race-refund-other");
    insertSettlement(fixture.walletId(), "round-race-refund-other", "PAYOUT", "10.00", null);
    doReturn(Optional.empty())
        .when(ledgerEntryRepository)
        .findByWalletIdAndExternalReferenceIdAndType(
            fixture.walletId(), "round-race-refund-other", TransactionType.REFUND);
    doReturn(Optional.empty())
        .when(ledgerEntryRepository)
        .findByWalletIdAndExternalReferenceIdAndType(
            fixture.walletId(), "round-race-refund-other", TransactionType.PAYOUT);
    doThrow(new DataIntegrityViolationException("duplicate settlement"))
        .when(ledgerEntryRepository)
        .saveAndFlush(any(LedgerEntry.class));

    mockMvc
        .perform(
            mutate(
                fixture.playerId(),
                "refunds",
                "refund:round-race-refund-other",
                "{\"amount\":5.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"round-race-refund-other\",\"reason\":\"VOID\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("SETTLEMENT_CONFLICT"));
    assertThat(walletRepository.findByPlayerId(fixture.playerId()).orElseThrow().getBalance())
        .isEqualByComparingTo("95.00");
    var anomaly =
        meterRegistry
            .find("casino.wallet.refund_anomaly.total")
            .tag("reason", "settlement_conflict")
            .counter();
    assertThat(anomaly).isNotNull();
    assertThat(java.util.Objects.requireNonNull(anomaly).count()).isGreaterThanOrEqualTo(1.0);
  }

  @Test
  @DisplayName(
      "PAYOUT unique violation with existing PAYOUT row resolves 409 EXTERNAL_REFERENCE_CONFLICT")
  void payoutUniqueViolationSameType() throws Exception {
    Fixture fixture = fixtureWithWager("round-race-payout-same");
    insertSettlement(fixture.walletId(), "round-race-payout-same", "PAYOUT", "10.00", null);
    doReturn(Optional.empty())
        .when(ledgerEntryRepository)
        .findByWalletIdAndExternalReferenceIdAndType(
            fixture.walletId(), "round-race-payout-same", TransactionType.PAYOUT);
    doThrow(new DataIntegrityViolationException("duplicate settlement"))
        .when(ledgerEntryRepository)
        .saveAndFlush(any(LedgerEntry.class));

    mockMvc
        .perform(
            mutate(
                fixture.playerId(),
                "payouts",
                "payout:round-race-payout-same",
                "{\"amount\":10.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"round-race-payout-same\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("EXTERNAL_REFERENCE_CONFLICT"));
    assertThat(walletRepository.findByPlayerId(fixture.playerId()).orElseThrow().getBalance())
        .isEqualByComparingTo("95.00");
  }

  @Test
  @DisplayName("PAYOUT unique violation with existing REFUND row resolves 409 SETTLEMENT_CONFLICT")
  void payoutUniqueViolationOtherType() throws Exception {
    Fixture fixture = fixtureWithWager("round-race-payout-other");
    insertSettlement(fixture.walletId(), "round-race-payout-other", "REFUND", "5.00", "VOID");
    doReturn(Optional.empty())
        .when(ledgerEntryRepository)
        .findByWalletIdAndExternalReferenceIdAndType(
            fixture.walletId(), "round-race-payout-other", TransactionType.PAYOUT);
    doReturn(Optional.empty())
        .when(ledgerEntryRepository)
        .findByWalletIdAndExternalReferenceIdAndType(
            fixture.walletId(), "round-race-payout-other", TransactionType.REFUND);
    doThrow(new DataIntegrityViolationException("duplicate settlement"))
        .when(ledgerEntryRepository)
        .saveAndFlush(any(LedgerEntry.class));

    mockMvc
        .perform(
            mutate(
                fixture.playerId(),
                "payouts",
                "payout:round-race-payout-other",
                "{\"amount\":10.00,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"round-race-payout-other\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.errorCode").value("SETTLEMENT_CONFLICT"));
    assertThat(walletRepository.findByPlayerId(fixture.playerId()).orElseThrow().getBalance())
        .isEqualByComparingTo("95.00");
  }

  private Fixture fixtureWithWager(String ref) {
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
                "race-" + id + "@example.com",
                "race_" + id.toString().substring(0, 8),
                "$2a$10$hash",
                PlayerStatus.ACTIVE,
                clock.instant()));
    Wallet wallet =
        walletRepository.saveAndFlush(
            new Wallet(
                UUID.randomUUID(),
                player.getId(),
                new BigDecimal("100.00"),
                Wallet.CURRENCY_PLAY,
                clock.instant()));
    walletService.debitGameWager(
        player.getId(), "wager:" + ref, new BigDecimal("5.00"), ref, GAME_ID, "slot-engine");
    return new Fixture(player.getId(), wallet.getId());
  }

  private void insertSettlement(
      UUID walletId,
      String ref,
      String type,
      String amount,
      @org.jspecify.annotations.Nullable String refundReason) {
    jdbcTemplate.update(
        "INSERT INTO ledger_entries (id, wallet_id, type, amount, balance_after, idempotency_key, external_reference_id, game_id, refund_reason, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        UUID.randomUUID(),
        walletId,
        type,
        new BigDecimal(amount),
        new BigDecimal("105.00"),
        type.toLowerCase() + ":" + ref,
        ref,
        GAME_ID,
        refundReason,
        java.sql.Timestamp.from(Instant.parse("2026-12-16T10:00:00Z")));
  }

  private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder mutate(
      UUID playerId, String action, String key, String body) {
    return post("/v1/internal/wallets/" + playerId + "/" + action)
        .header(
            HttpHeaders.AUTHORIZATION,
            "Bearer "
                + InternalSecurityTestTokens.validServiceToken(
                    InternalWalletTestSupport.CLOCK.instant()))
        .header("Idempotency-Key", key)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  private record Fixture(UUID playerId, UUID walletId) {}
}
