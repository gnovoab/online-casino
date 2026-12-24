package com.gnovoab.casino.wallet.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.gnovoab.casino.player.domain.Player;
import com.gnovoab.casino.player.domain.PlayerStatus;
import com.gnovoab.casino.player.repository.PlayerRepository;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.wallet.config.WalletProperties;
import com.gnovoab.casino.wallet.domain.IdempotencyRecord;
import com.gnovoab.casino.wallet.domain.LedgerEntry;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.domain.WalletTransactionResponse;
import com.gnovoab.casino.wallet.repository.IdempotencyRecordRepository;
import com.gnovoab.casino.wallet.repository.LedgerEntryRepository;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

@DisplayName("WalletTransactionService Unit Tests (deposit)")
class WalletTransactionServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-11T10:20:00Z");
  private static final String KEY = "deposit-0001";

  private PlayerRepository playerRepository;
  private WalletRepository walletRepository;
  private LedgerEntryRepository ledgerEntryRepository;
  private IdempotencyRecordRepository idempotencyRecordRepository;
  private WalletTransactionService service;

  @BeforeEach
  void setUp() {
    playerRepository = mock(PlayerRepository.class);
    walletRepository = mock(WalletRepository.class);
    ledgerEntryRepository = mock(LedgerEntryRepository.class);
    idempotencyRecordRepository = mock(IdempotencyRecordRepository.class);
    service =
        new WalletTransactionService(
            playerRepository,
            walletRepository,
            ledgerEntryRepository,
            idempotencyRecordRepository,
            mock(com.gnovoab.casino.wallet.service.SettlementConflictResolver.class),
            new WalletProperties(
                new BigDecimal("10000.00"),
                new BigDecimal("1000000.00"),
                48L,
                new BigDecimal("1000")),
            Clock.fixed(NOW, ZoneOffset.UTC),
            new SimpleMeterRegistry());
  }

  @Test
  @DisplayName(
      "AC-WAL-1: deposit credits wallet (balance+updatedAt), appends ledger, stores marker")
  void depositAppliesCreditLedgerAndMarker() throws Exception {
    UUID playerId = UUID.randomUUID();
    Wallet wallet =
        new Wallet(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("100.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);
    stubLocked(playerId, PlayerStatus.ACTIVE, wallet);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.empty());

    WalletTransactionResponse actual = service.deposit(playerId, KEY, new BigDecimal("250.00"));

    assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("350.00"));
    assertThat(wallet.getBalance().scale()).isEqualTo(2);
    assertThat(wallet.getUpdatedAt()).isEqualTo(NOW);
    assertThat(actual.walletId()).isEqualTo(wallet.getId());
    assertThat(actual.type()).isEqualTo(TransactionType.DEPOSIT);
    assertThat(actual.amount()).isEqualByComparingTo(new BigDecimal("250.00"));
    assertThat(actual.balanceAfter()).isEqualByComparingTo(new BigDecimal("350.00"));
    assertThat(actual.createdAt()).isEqualTo(NOW);

    ArgumentCaptor<LedgerEntry> ledgerCaptor = ArgumentCaptor.forClass(LedgerEntry.class);
    verify(ledgerEntryRepository).save(ledgerCaptor.capture());
    LedgerEntry entry = ledgerCaptor.getValue();
    assertThat(entry.getId()).isEqualTo(actual.transactionId());
    assertThat(entry.getWalletId()).isEqualTo(wallet.getId());
    assertThat(entry.getType()).isEqualTo(TransactionType.DEPOSIT);
    assertThat(entry.getAmount()).isEqualByComparingTo(new BigDecimal("250.00"));
    assertThat(entry.getBalanceAfter()).isEqualByComparingTo(new BigDecimal("350.00"));
    assertThat(entry.getIdempotencyKey()).isEqualTo(KEY);
    assertThat(entry.getCreatedAt()).isEqualTo(NOW);

    ArgumentCaptor<IdempotencyRecord> markerCaptor =
        ArgumentCaptor.forClass(IdempotencyRecord.class);
    verify(idempotencyRecordRepository).save(markerCaptor.capture());
    IdempotencyRecord marker = markerCaptor.getValue();
    assertThat(marker.getRequestHash()).isEqualTo(expectedHash("DEPOSIT", "250.00"));
    assertThat(marker.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofHours(24)));
    assertThat(marker.getResponseBody()).contains(actual.transactionId().toString());
  }

  @Test
  @DisplayName("AC-WAL-2: replay with same key+payload returns stored response, wallet untouched")
  void depositReplayReturnsStoredResponseWithoutCredit() throws Exception {
    UUID playerId = UUID.randomUUID();
    Wallet wallet =
        new Wallet(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("350.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);
    stubLocked(playerId, PlayerStatus.ACTIVE, wallet);
    WalletTransactionResponse stored =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.DEPOSIT,
            new BigDecimal("250.00"),
            new BigDecimal("350.00"),
            null,
            null,
            NOW.minusSeconds(60));
    IdempotencyRecord record =
        storedRecord(wallet.getId(), expectedHash("DEPOSIT", "250.00"), stored);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.of(record));

    WalletTransactionResponse actual = service.deposit(playerId, KEY, new BigDecimal("250.00"));

    assertThat(actual).isEqualTo(stored);
    assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("350.00"));
    assertThat(wallet.getUpdatedAt()).isEqualTo(Instant.EPOCH);
    verify(ledgerEntryRepository, never()).save(any());
    verify(idempotencyRecordRepository, never()).save(any());
  }

  @Test
  @DisplayName("AC-WAL-2: same key with different payload conflicts 409 IDEMPOTENCY_KEY_CONFLICT")
  void depositConflictingPayloadThrows409() throws Exception {
    UUID playerId = UUID.randomUUID();
    Wallet wallet =
        new Wallet(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("350.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);
    stubLocked(playerId, PlayerStatus.ACTIVE, wallet);
    WalletTransactionResponse stored =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.DEPOSIT,
            new BigDecimal("250.00"),
            new BigDecimal("350.00"),
            null,
            null,
            NOW.minusSeconds(60));
    when(idempotencyRecordRepository.findById(any()))
        .thenReturn(
            Optional.of(storedRecord(wallet.getId(), expectedHash("DEPOSIT", "250.00"), stored)));

    assertThatThrownBy(() -> service.deposit(playerId, KEY, new BigDecimal("500.00")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.CONFLICT);
          assertThat(ce.getErrorCode()).isEqualTo("IDEMPOTENCY_KEY_CONFLICT");
          assertThat(ce.getTitle()).isEqualTo("Idempotency Key Conflict");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });

    assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("350.00"));
    verify(ledgerEntryRepository, never()).save(any());
  }

  @Test
  @DisplayName("Expired marker (24h retention elapsed) is treated as a brand-new deposit")
  void depositWithExpiredMarkerAppliesAsNew() throws Exception {
    UUID playerId = UUID.randomUUID();
    Wallet wallet =
        new Wallet(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("100.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);
    stubLocked(playerId, PlayerStatus.ACTIVE, wallet);
    WalletTransactionResponse stored =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.DEPOSIT,
            new BigDecimal("250.00"),
            new BigDecimal("350.00"),
            null,
            null,
            NOW.minus(Duration.ofDays(2)));
    // Same hash but expired at exactly NOW (expires_at == now is no longer after now).
    IdempotencyRecord expired =
        new IdempotencyRecord(
            wallet.getId(),
            KEY,
            expectedHash("DEPOSIT", "250.00"),
            200,
            newMapper().writeValueAsString(stored),
            NOW.minus(Duration.ofHours(24)),
            NOW);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.of(expired));

    WalletTransactionResponse actual = service.deposit(playerId, KEY, new BigDecimal("250.00"));

    assertThat(actual.transactionId()).isNotEqualTo(stored.transactionId());
    assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("350.00"));
    verify(idempotencyRecordRepository, never()).delete(any());
    verify(idempotencyRecordRepository).save(expired);
    assertThat(expired.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofHours(24)));
    verify(ledgerEntryRepository).save(any());
  }

  @Test
  @DisplayName(
      "AC-WAL-8: SELF_EXCLUDED re-checked under player lock -> 403, wallet never locked/read")
  void depositSelfExcludedUnderLockThrows403() {
    UUID playerId = UUID.randomUUID();
    when(playerRepository.findByIdForUpdate(playerId))
        .thenReturn(Optional.of(player(playerId, PlayerStatus.SELF_EXCLUDED)));

    assertThatThrownBy(() -> service.deposit(playerId, KEY, new BigDecimal("250.00")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("SELF_EXCLUDED");
          assertThat(ce.isClearRefreshCookie()).isTrue();
        });

    verify(walletRepository, never()).findByPlayerIdForUpdate(any());
    verify(ledgerEntryRepository, never()).save(any());
  }

  @Test
  @DisplayName("Missing player under lock fails closed 401")
  void depositMissingPlayerThrows401() {
    UUID playerId = UUID.randomUUID();
    when(playerRepository.findByIdForUpdate(playerId)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.deposit(playerId, KEY, new BigDecimal("250.00")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });

    verify(walletRepository, never()).findByPlayerIdForUpdate(any());
  }

  @Test
  @DisplayName(
      "Missing wallet row is invariant violation: static-message IllegalStateException (PD-1)")
  void depositMissingWalletThrowsIllegalState() {
    UUID playerId = UUID.randomUUID();
    when(playerRepository.findByIdForUpdate(playerId))
        .thenReturn(Optional.of(player(playerId, PlayerStatus.ACTIVE)));
    when(walletRepository.findByPlayerIdForUpdate(playerId)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.deposit(playerId, KEY, new BigDecimal("250.00")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Wallet invariant violated: ACTIVE player has no wallet row")
        .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(playerId.toString()));
  }

  @Test
  @DisplayName(
      "AC-WAL-3: withdrawal debits wallet (balance+updatedAt), appends WITHDRAWAL ledger and marker")
  void withdrawAppliesDebitLedgerAndMarker() throws Exception {
    UUID playerId = UUID.randomUUID();
    Wallet wallet =
        new Wallet(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("100.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);
    stubLocked(playerId, PlayerStatus.ACTIVE, wallet);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.empty());

    WalletTransactionResponse actual =
        service.withdraw(playerId, "withdraw-0001", new BigDecimal("60.00"));

    assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("40.00"));
    assertThat(wallet.getBalance().scale()).isEqualTo(2);
    assertThat(wallet.getUpdatedAt()).isEqualTo(NOW);
    assertThat(actual.walletId()).isEqualTo(wallet.getId());
    assertThat(actual.type()).isEqualTo(TransactionType.WITHDRAWAL);
    assertThat(actual.amount()).isEqualByComparingTo(new BigDecimal("60.00"));
    assertThat(actual.balanceAfter()).isEqualByComparingTo(new BigDecimal("40.00"));
    assertThat(actual.createdAt()).isEqualTo(NOW);

    ArgumentCaptor<LedgerEntry> ledgerCaptor = ArgumentCaptor.forClass(LedgerEntry.class);
    verify(ledgerEntryRepository).save(ledgerCaptor.capture());
    LedgerEntry entry = ledgerCaptor.getValue();
    assertThat(entry.getId()).isEqualTo(actual.transactionId());
    assertThat(entry.getWalletId()).isEqualTo(wallet.getId());
    assertThat(entry.getType()).isEqualTo(TransactionType.WITHDRAWAL);
    assertThat(entry.getAmount()).isEqualByComparingTo(new BigDecimal("60.00"));
    assertThat(entry.getBalanceAfter()).isEqualByComparingTo(new BigDecimal("40.00"));
    assertThat(entry.getIdempotencyKey()).isEqualTo("withdraw-0001");
    assertThat(entry.getCreatedAt()).isEqualTo(NOW);

    ArgumentCaptor<IdempotencyRecord> markerCaptor =
        ArgumentCaptor.forClass(IdempotencyRecord.class);
    verify(idempotencyRecordRepository).save(markerCaptor.capture());
    IdempotencyRecord marker = markerCaptor.getValue();
    assertThat(marker.getRequestHash()).isEqualTo(expectedHash("WITHDRAWAL", "60.00"));
    assertThat(marker.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofHours(24)));
    assertThat(marker.getResponseBody()).contains(actual.transactionId().toString());
    verify(walletRepository).save(wallet);
  }

  @Test
  @DisplayName("AC-WAL-3/BR-WAL-3: withdrawal replay returns stored response, wallet untouched")
  void withdrawReplayReturnsStoredResponseWithoutDebit() throws Exception {
    UUID playerId = UUID.randomUUID();
    Wallet wallet =
        new Wallet(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("40.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);
    stubLocked(playerId, PlayerStatus.ACTIVE, wallet);
    WalletTransactionResponse stored =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WITHDRAWAL,
            new BigDecimal("60.00"),
            new BigDecimal("40.00"),
            null,
            null,
            NOW.minusSeconds(60));
    IdempotencyRecord record =
        storedRecord(wallet.getId(), expectedHash("WITHDRAWAL", "60.00"), stored);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.of(record));

    WalletTransactionResponse actual =
        service.withdraw(playerId, "withdraw-0001", new BigDecimal("60.00"));

    assertThat(actual).isEqualTo(stored);
    assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("40.00"));
    assertThat(wallet.getUpdatedAt()).isEqualTo(Instant.EPOCH);
    verify(ledgerEntryRepository, never()).save(any());
    verify(idempotencyRecordRepository, never()).save(any());
  }

  @Test
  @DisplayName(
      "BR-WAL-3: replayed withdrawal is checked before balance, so it replays 200 when balance"
          + " is now below the original amount")
  void withdrawReplayReturnsStoredResponseEvenWhenBalanceNowInsufficient() throws Exception {
    UUID playerId = UUID.randomUUID();
    Wallet wallet =
        new Wallet(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("5.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);
    stubLocked(playerId, PlayerStatus.ACTIVE, wallet);
    WalletTransactionResponse stored =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WITHDRAWAL,
            new BigDecimal("80.00"),
            new BigDecimal("20.00"),
            null,
            null,
            NOW.minusSeconds(60));
    IdempotencyRecord record =
        storedRecord(wallet.getId(), expectedHash("WITHDRAWAL", "80.00"), stored);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.of(record));

    WalletTransactionResponse actual =
        service.withdraw(playerId, "withdraw-0001", new BigDecimal("80.00"));

    assertThat(actual).isEqualTo(stored);
    assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("5.00"));
    verify(ledgerEntryRepository, never()).save(any());
    verify(idempotencyRecordRepository, never()).save(any());
  }

  @Test
  @DisplayName(
      "AC-WAL-3/BR-WAL-3: same withdrawal key with different amount conflicts 409"
          + " IDEMPOTENCY_KEY_CONFLICT")
  void withdrawConflictingPayloadThrows409() throws Exception {
    UUID playerId = UUID.randomUUID();
    Wallet wallet =
        new Wallet(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("100.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);
    stubLocked(playerId, PlayerStatus.ACTIVE, wallet);
    WalletTransactionResponse stored =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WITHDRAWAL,
            new BigDecimal("60.00"),
            new BigDecimal("40.00"),
            null,
            null,
            NOW.minusSeconds(60));
    when(idempotencyRecordRepository.findById(any()))
        .thenReturn(
            Optional.of(storedRecord(wallet.getId(), expectedHash("WITHDRAWAL", "60.00"), stored)));

    assertThatThrownBy(() -> service.withdraw(playerId, "withdraw-0001", new BigDecimal("50.00")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.CONFLICT);
          assertThat(ce.getErrorCode()).isEqualTo("IDEMPOTENCY_KEY_CONFLICT");
          assertThat(ce.getTitle()).isEqualTo("Idempotency Key Conflict");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });

    assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("100.00"));
    verify(ledgerEntryRepository, never()).save(any());
    verify(walletRepository, never()).save(any());
  }

  @Test
  @DisplayName(
      "BR-WAL-3: a withdrawal key previously used for a deposit conflicts 409 (operationType)")
  void withdrawKeyReusedFromDepositConflicts409() throws Exception {
    UUID playerId = UUID.randomUUID();
    Wallet wallet =
        new Wallet(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("100.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);
    stubLocked(playerId, PlayerStatus.ACTIVE, wallet);
    WalletTransactionResponse stored =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.DEPOSIT,
            new BigDecimal("60.00"),
            new BigDecimal("160.00"),
            null,
            null,
            NOW.minusSeconds(60));
    when(idempotencyRecordRepository.findById(any()))
        .thenReturn(
            Optional.of(storedRecord(wallet.getId(), expectedHash("DEPOSIT", "60.00"), stored)));

    assertThatThrownBy(() -> service.withdraw(playerId, "withdraw-0001", new BigDecimal("60.00")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.CONFLICT);
          assertThat(ce.getErrorCode()).isEqualTo("IDEMPOTENCY_KEY_CONFLICT");
        });

    assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("100.00"));
    verify(ledgerEntryRepository, never()).save(any());
  }

  @Test
  @DisplayName("Expired withdrawal marker (24h retention elapsed) applies as a new withdrawal")
  void withdrawWithExpiredMarkerAppliesAsNew() throws Exception {
    UUID playerId = UUID.randomUUID();
    Wallet wallet =
        new Wallet(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("200.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);
    stubLocked(playerId, PlayerStatus.ACTIVE, wallet);
    WalletTransactionResponse stored =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            wallet.getId(),
            TransactionType.WITHDRAWAL,
            new BigDecimal("60.00"),
            new BigDecimal("140.00"),
            null,
            null,
            NOW.minus(Duration.ofDays(2)));
    // expires_at == now is no longer "after now" and must be treated as elapsed.
    IdempotencyRecord expired =
        new IdempotencyRecord(
            wallet.getId(),
            "withdraw-0001",
            expectedHash("WITHDRAWAL", "60.00"),
            200,
            newMapper().writeValueAsString(stored),
            NOW.minus(Duration.ofHours(24)),
            NOW);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.of(expired));

    WalletTransactionResponse actual =
        service.withdraw(playerId, "withdraw-0001", new BigDecimal("60.00"));

    assertThat(actual.transactionId()).isNotEqualTo(stored.transactionId());
    assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("140.00"));
    verify(idempotencyRecordRepository, never()).delete(any());
    verify(idempotencyRecordRepository).save(expired);
    assertThat(expired.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofHours(24)));
    verify(ledgerEntryRepository).save(any());
  }

  @Test
  @DisplayName(
      "AC-WAL-3: insufficient funds rejects 422 INSUFFICIENT_FUNDS and leaves wallet untouched")
  void withdrawInsufficientFundsThrows422() {
    UUID playerId = UUID.randomUUID();
    Wallet wallet =
        new Wallet(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("40.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);
    stubLocked(playerId, PlayerStatus.ACTIVE, wallet);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.withdraw(playerId, "withdraw-0001", new BigDecimal("50.00")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
          assertThat(ce.getErrorCode()).isEqualTo("INSUFFICIENT_FUNDS");
          assertThat(ce.getTitle()).isEqualTo("Insufficient Funds");
          assertThat(ce.getMessage())
              .isEqualTo("Requested withdrawal exceeds available play-money balance.");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });

    assertThat(wallet.getBalance()).isEqualByComparingTo(new BigDecimal("40.00"));
    assertThat(wallet.getUpdatedAt()).isEqualTo(Instant.EPOCH);
    verify(walletRepository, never()).save(any());
    verify(ledgerEntryRepository, never()).save(any());
    verify(idempotencyRecordRepository, never()).save(any());
  }

  @Test
  @DisplayName("AC-WAL-3: withdrawing exactly the available balance succeeds and leaves 0.00")
  void withdrawExactBalanceDebitsToZero() {
    UUID playerId = UUID.randomUUID();
    Wallet wallet =
        new Wallet(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("60.00"),
            Wallet.CURRENCY_PLAY,
            Instant.EPOCH);
    stubLocked(playerId, PlayerStatus.ACTIVE, wallet);
    when(idempotencyRecordRepository.findById(any())).thenReturn(Optional.empty());

    WalletTransactionResponse actual =
        service.withdraw(playerId, "withdraw-0001", new BigDecimal("60.00"));

    assertThat(actual.balanceAfter()).isEqualByComparingTo(BigDecimal.ZERO.setScale(2));
    assertThat(wallet.getBalance()).isEqualByComparingTo(BigDecimal.ZERO.setScale(2));
    assertThat(wallet.getBalance().scale()).isEqualTo(2);
    verify(ledgerEntryRepository).save(any());
  }

  @Test
  @DisplayName(
      "AC-WAL-8/AC-SE-8: SELF_EXCLUDED re-checked under player lock -> 403, wallet never locked")
  void withdrawSelfExcludedUnderLockThrows403() {
    UUID playerId = UUID.randomUUID();
    when(playerRepository.findByIdForUpdate(playerId))
        .thenReturn(Optional.of(player(playerId, PlayerStatus.SELF_EXCLUDED)));

    assertThatThrownBy(() -> service.withdraw(playerId, "withdraw-0001", new BigDecimal("60.00")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("SELF_EXCLUDED");
          assertThat(ce.isClearRefreshCookie()).isTrue();
        });

    verify(walletRepository, never()).findByPlayerIdForUpdate(any());
    verify(ledgerEntryRepository, never()).save(any());
    verify(idempotencyRecordRepository, never()).save(any());
  }

  @Test
  @DisplayName("Withdrawal with missing player under lock fails closed 401")
  void withdrawMissingPlayerThrows401() {
    UUID playerId = UUID.randomUUID();
    when(playerRepository.findByIdForUpdate(playerId)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.withdraw(playerId, "withdraw-0001", new BigDecimal("60.00")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });

    verify(walletRepository, never()).findByPlayerIdForUpdate(any());
  }

  @Test
  @DisplayName(
      "Withdrawal missing wallet row is invariant violation: static-message IllegalStateException")
  void withdrawMissingWalletThrowsIllegalState() {
    UUID playerId = UUID.randomUUID();
    when(playerRepository.findByIdForUpdate(playerId))
        .thenReturn(Optional.of(player(playerId, PlayerStatus.ACTIVE)));
    when(walletRepository.findByPlayerIdForUpdate(playerId)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.withdraw(playerId, "withdraw-0001", new BigDecimal("60.00")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Wallet invariant violated: ACTIVE player has no wallet row")
        .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(playerId.toString()));
  }

  private static ObjectMapper newMapper() {
    return JsonMapper.builder().addModule(new JavaTimeModule()).build();
  }

  private void stubLocked(UUID playerId, PlayerStatus status, Wallet wallet) {
    when(playerRepository.findByIdForUpdate(playerId))
        .thenReturn(Optional.of(player(playerId, status)));
    when(walletRepository.findByPlayerIdForUpdate(playerId)).thenReturn(Optional.of(wallet));
  }

  private IdempotencyRecord storedRecord(
      UUID walletId, String hash, WalletTransactionResponse stored) throws Exception {
    return new IdempotencyRecord(
        walletId,
        KEY,
        hash,
        200,
        newMapper().writeValueAsString(stored),
        stored.createdAt(),
        stored.createdAt().plus(Duration.ofHours(24)));
  }

  private static String expectedHash(String type, String amountPlain) throws Exception {
    byte[] digest =
        MessageDigest.getInstance("SHA-256")
            .digest((type + "|" + amountPlain).getBytes(StandardCharsets.UTF_8));
    return HexFormat.of().formatHex(digest);
  }

  private static Player player(UUID id, PlayerStatus status) {
    return new Player(
        id,
        "Jane",
        "Doe",
        LocalDate.of(1992, 5, 14),
        "10 Downing Street",
        "London",
        "SW1A 2AA",
        "GB",
        "jane@example.com",
        "jane_doe",
        "$2a$10$hash",
        status,
        NOW.minusSeconds(3600));
  }
}
