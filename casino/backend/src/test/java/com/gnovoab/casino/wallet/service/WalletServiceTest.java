package com.gnovoab.casino.wallet.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.PlayerAccessStatusPort;
import com.gnovoab.casino.wallet.config.WalletProperties;
import com.gnovoab.casino.wallet.domain.RefundReason;
import com.gnovoab.casino.wallet.domain.TransactionPageResponse;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.domain.WalletResponse;
import com.gnovoab.casino.wallet.domain.WalletTransactionResponse;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpStatus;

@DisplayName("WalletService Unit Tests")
class WalletServiceTest {

  private static final Instant UPDATED_AT = Instant.parse("2026-12-11T10:20:00Z");

  private WalletRepository walletRepository;
  private PlayerAccessStatusPort playerAccessStatusPort;
  private WalletTransactionService walletTransactionService;
  private WalletService service;

  @BeforeEach
  void setUp() {
    walletRepository = mock(WalletRepository.class);
    playerAccessStatusPort = mock(PlayerAccessStatusPort.class);
    walletTransactionService = mock(WalletTransactionService.class);
    service =
        new WalletService(
            walletRepository,
            playerAccessStatusPort,
            walletTransactionService,
            new WalletProperties(
                new BigDecimal("10000.00"),
                new BigDecimal("1000000.00"),
                48L,
                new BigDecimal("1000")));
  }

  @Test
  @DisplayName("AC-3.1: ACTIVE player returns DTO mapped exactly from the wallet row")
  void getMyWalletReturnsExactContractDto() {
    UUID playerId = UUID.randomUUID();
    UUID walletId = UUID.randomUUID();
    Wallet wallet =
        new Wallet(walletId, playerId, new BigDecimal("250.00"), Wallet.CURRENCY_PLAY, UPDATED_AT);
    when(playerAccessStatusPort.lookupStatus(playerId))
        .thenReturn(PlayerAccessStatusPort.AccessStatus.ACTIVE);
    when(walletRepository.findByPlayerId(playerId)).thenReturn(Optional.of(wallet));

    WalletResponse actual = service.getMyWallet(playerId);

    assertThat(actual.walletId()).isEqualTo(walletId);
    assertThat(actual.playerId()).isEqualTo(playerId);
    assertThat(actual.balance()).isEqualByComparingTo(new BigDecimal("250.00"));
    assertThat(actual.balance().scale()).isEqualTo(2);
    assertThat(actual.currency()).isEqualTo("PLAY");
    assertThat(actual.updatedAt()).isEqualTo(UPDATED_AT);
    assertThat(actual).isEqualTo(WalletResponse.fromWallet(wallet));
  }

  @Test
  @DisplayName("Null player id (no principal) fails closed with 401 without any lookup")
  void getMyWalletNullPlayerIdThrows401() {
    assertThatThrownBy(() -> service.getMyWallet(null))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });

    verifyNoInteractions(playerAccessStatusPort, walletRepository);
  }

  @Test
  @DisplayName("AC-WAL-8: SELF_EXCLUDED player is rejected with 403 and wallet is never read")
  void getMyWalletSelfExcludedThrows403() {
    UUID playerId = UUID.randomUUID();
    when(playerAccessStatusPort.lookupStatus(playerId))
        .thenReturn(PlayerAccessStatusPort.AccessStatus.SELF_EXCLUDED);

    assertThatThrownBy(() -> service.getMyWallet(playerId))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("SELF_EXCLUDED");
          assertThat(ce.getTitle()).isEqualTo("Self-Excluded");
          assertThat(ce.getMessage()).isEqualTo("Account is blocked due to active self-exclusion.");
          assertThat(ce.isClearRefreshCookie()).isTrue();
        });

    verify(walletRepository, never()).findByPlayerId(any());
  }

  @Test
  @DisplayName("Missing player fails closed with 401 UNAUTHORIZED")
  void getMyWalletMissingPlayerThrows401() {
    UUID playerId = UUID.randomUUID();
    when(playerAccessStatusPort.lookupStatus(playerId))
        .thenReturn(PlayerAccessStatusPort.AccessStatus.NOT_FOUND);

    assertThatThrownBy(() -> service.getMyWallet(playerId))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });

    verify(walletRepository, never()).findByPlayerId(any());
  }

  @Test
  @DisplayName(
      "ACTIVE player without a wallet row is a corruption-class invariant violation:"
          + " IllegalStateException with static message (CR-2)")
  void getMyWalletMissingWalletThrowsIllegalState() {
    UUID playerId = UUID.randomUUID();
    when(playerAccessStatusPort.lookupStatus(playerId))
        .thenReturn(PlayerAccessStatusPort.AccessStatus.ACTIVE);
    when(walletRepository.findByPlayerId(playerId)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.getMyWallet(playerId))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Wallet invariant violated: ACTIVE player has no wallet row")
        .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(playerId.toString()));
  }

  @Test
  @DisplayName(
      "AC-WAL-1: deposit delegates to the transaction service with principal id, key, amount")
  void depositDelegatesToTransactionService() {
    UUID playerId = UUID.randomUUID();
    WalletTransactionResponse expected =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            UUID.randomUUID(),
            com.gnovoab.casino.wallet.domain.TransactionType.DEPOSIT,
            new BigDecimal("250.00"),
            new BigDecimal("250.00"),
            null,
            null,
            UPDATED_AT);
    when(walletTransactionService.deposit(playerId, "key-12345678", new BigDecimal("250.00")))
        .thenReturn(expected);

    WalletTransactionResponse actual =
        service.deposit(playerId, "key-12345678", new BigDecimal("250.00"));

    assertThat(actual).isEqualTo(expected);
    verify(walletTransactionService).deposit(playerId, "key-12345678", new BigDecimal("250.00"));
  }

  @Test
  @DisplayName(
      "Deposit with null principal fails closed 401 without touching the transaction service")
  void depositNullPrincipalThrows401() {
    assertThatThrownBy(() -> service.deposit(null, "key-12345678", new BigDecimal("250.00")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });

    verifyNoInteractions(walletTransactionService);
  }

  static List<String> invalidIdempotencyKeys() {
    return java.util.Arrays.asList(null, "", "short", "1234567", "x".repeat(129));
  }

  @ParameterizedTest(name = "key={0} -> 400 VALIDATION_ERROR, tx service untouched")
  @MethodSource("invalidIdempotencyKeys")
  @DisplayName("Missing/short/overlong Idempotency-Key fails 400 before any transaction")
  void depositInvalidIdempotencyKeyThrows400(String key) {
    assertThatThrownBy(() -> service.deposit(UUID.randomUUID(), key, new BigDecimal("250.00")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(ce.getErrorCode()).isEqualTo("VALIDATION_ERROR");
          assertThat(ce.getTitle()).isEqualTo("Validation Failed");
          assertThat(ce.getMessage())
              .isEqualTo("Header 'Idempotency-Key' is required and must be 8-128 characters.");
        });

    verifyNoInteractions(walletTransactionService);
  }

  @Test
  @DisplayName(
      "AC-WAL-3: withdraw delegates to the transaction service with principal id, key, amount")
  void withdrawDelegatesToTransactionService() {
    UUID playerId = UUID.randomUUID();
    WalletTransactionResponse expected =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            UUID.randomUUID(),
            TransactionType.WITHDRAWAL,
            new BigDecimal("60.00"),
            new BigDecimal("40.00"),
            null,
            null,
            UPDATED_AT);
    when(walletTransactionService.withdraw(playerId, "key-12345678", new BigDecimal("60.00")))
        .thenReturn(expected);

    WalletTransactionResponse actual =
        service.withdraw(playerId, "key-12345678", new BigDecimal("60.00"));

    assertThat(actual).isEqualTo(expected);
    verify(walletTransactionService).withdraw(playerId, "key-12345678", new BigDecimal("60.00"));
  }

  @Test
  @DisplayName(
      "Withdrawal with null principal fails closed 401 without touching transaction service")
  void withdrawNullPrincipalThrows401() {
    assertThatThrownBy(() -> service.withdraw(null, "key-12345678", new BigDecimal("60.00")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });

    verifyNoInteractions(walletTransactionService);
  }

  @ParameterizedTest(name = "key={0} -> 400 VALIDATION_ERROR, tx service untouched")
  @MethodSource("invalidIdempotencyKeys")
  @DisplayName(
      "Withdrawal with missing/short/overlong Idempotency-Key fails 400 before transaction")
  void withdrawInvalidIdempotencyKeyThrows400(String key) {
    assertThatThrownBy(() -> service.withdraw(UUID.randomUUID(), key, new BigDecimal("60.00")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(ce.getErrorCode()).isEqualTo("VALIDATION_ERROR");
          assertThat(ce.getTitle()).isEqualTo("Validation Failed");
          assertThat(ce.getMessage())
              .isEqualTo("Header 'Idempotency-Key' is required and must be 8-128 characters.");
        });

    verifyNoInteractions(walletTransactionService);
  }

  @Test
  @DisplayName("Internal WAGER validation delegates valid inputs and rejects invalid inputs 400")
  void internalWagerValidationAndDelegation() {
    UUID playerId = UUID.randomUUID();
    WalletTransactionResponse expected =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            UUID.randomUUID(),
            TransactionType.WAGER,
            new BigDecimal("2.50"),
            new BigDecimal("97.50"),
            "classic-3reel",
            "round-001",
            UPDATED_AT);
    when(walletTransactionService.debitGameWager(
            playerId,
            "wager:round-001",
            new BigDecimal("2.50"),
            "round-001",
            "classic-3reel",
            "slot-engine"))
        .thenReturn(expected);

    assertThat(
            service.debitGameWager(
                playerId,
                "wager:round-001",
                new BigDecimal("2.50"),
                "round-001",
                "classic-3reel",
                "slot-engine"))
        .isEqualTo(expected);

    assertValidationError(() ->
        service.debitGameWager(
            null,
            "wager:round-001",
            new BigDecimal("2.50"),
            "round-001",
            "classic-3reel",
            "slot-engine"));
    assertValidationError(() ->
        service.debitGameWager(
            playerId,
            " short ",
            new BigDecimal("2.50"),
            "round-001",
            "classic-3reel",
            "slot-engine"));
    assertValidationError(() ->
        service.debitGameWager(
            playerId,
            "wager:round-001",
            new BigDecimal("2.50"),
            "bad space",
            "classic-3reel",
            "slot-engine"));
    assertValidationError(() ->
        service.debitGameWager(
            playerId,
            "wager:round-001",
            new BigDecimal("2.50"),
            "round-001",
            "Classic-3Reel",
            "slot-engine"));
    assertValidationError(() ->
        service.debitGameWager(
            playerId,
            "wager:round-001",
            new BigDecimal("1.999"),
            "round-001",
            "classic-3reel",
            "slot-engine"));
    assertValidationError(() ->
        service.debitGameWager(
            playerId,
            "wager:round-001",
            new BigDecimal("0.00"),
            "round-001",
            "classic-3reel",
            "slot-engine"));
    assertValidationError(() ->
        service.debitGameWager(
            playerId,
            "wager:round-001",
            new BigDecimal("10000.01"),
            "round-001",
            "classic-3reel",
            "slot-engine"));
    verify(walletTransactionService)
        .debitGameWager(
            playerId,
            "wager:round-001",
            new BigDecimal("2.50"),
            "round-001",
            "classic-3reel",
            "slot-engine");
    org.mockito.Mockito.verifyNoMoreInteractions(walletTransactionService);
  }

  @Test
  @DisplayName("Internal PAYOUT validation delegates and enforces 1,000,000.00 max")
  void internalPayoutValidationAndDelegation() {
    UUID playerId = UUID.randomUUID();
    WalletTransactionResponse expected =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            UUID.randomUUID(),
            TransactionType.PAYOUT,
            new BigDecimal("12.50"),
            new BigDecimal("112.50"),
            "classic-3reel",
            "round-001",
            UPDATED_AT);
    when(walletTransactionService.creditGamePayout(
            playerId,
            "payout:round-001",
            new BigDecimal("12.50"),
            "round-001",
            "classic-3reel",
            "slot-engine"))
        .thenReturn(expected);

    assertThat(
            service.creditGamePayout(
                playerId,
                "payout:round-001",
                new BigDecimal("12.50"),
                "round-001",
                "classic-3reel",
                "slot-engine"))
        .isEqualTo(expected);
    assertValidationError(() ->
        service.creditGamePayout(
            null,
            "payout:round-001",
            new BigDecimal("12.50"),
            "round-001",
            "classic-3reel",
            "slot-engine"));
    assertValidationError(() ->
        service.creditGamePayout(
            playerId,
            "payout:round-001",
            new BigDecimal("1000000.01"),
            "round-001",
            "classic-3reel",
            "slot-engine"));
    verify(walletTransactionService)
        .creditGamePayout(
            playerId,
            "payout:round-001",
            new BigDecimal("12.50"),
            "round-001",
            "classic-3reel",
            "slot-engine");
    org.mockito.Mockito.verifyNoMoreInteractions(walletTransactionService);
  }

  @Test
  @DisplayName("Internal REFUND validates inputs, no mutable cap pre-DB, and delegates")
  void internalRefundValidationAndDelegation() {
    UUID playerId = UUID.randomUUID();
    WalletTransactionResponse expected =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            UUID.randomUUID(),
            TransactionType.REFUND,
            new BigDecimal("500000.00"),
            new BigDecimal("600000.00"),
            "classic-3reel",
            "round-001",
            UPDATED_AT);
    when(walletTransactionService.refund(
            playerId,
            "refund:round-001",
            new BigDecimal("500000.00"),
            "round-001",
            "classic-3reel",
            RefundReason.VOID,
            "slot-engine"))
        .thenReturn(expected);

    assertThat(
            service.refundGameWager(
                playerId,
                "refund:round-001",
                new BigDecimal("500000.00"),
                "round-001",
                "classic-3reel",
                RefundReason.VOID,
                "slot-engine"))
        .isEqualTo(expected);
    assertValidationError(() ->
        service.refundGameWager(
            null,
            "refund:round-001",
            new BigDecimal("2.50"),
            "round-001",
            "classic-3reel",
            RefundReason.VOID,
            "slot-engine"));
    assertValidationError(() ->
        service.refundGameWager(
            playerId,
            "refund:round-001",
            new BigDecimal("2.50"),
            "round-001",
            "classic-3reel",
            null,
            "slot-engine"));
    assertValidationError(() ->
        service.refundGameWager(
            playerId,
            " short ",
            new BigDecimal("2.50"),
            "round-001",
            "classic-3reel",
            RefundReason.VOID,
            "slot-engine"));
    assertValidationError(() ->
        service.refundGameWager(
            playerId,
            "refund:round-001",
            new BigDecimal("2.50"),
            "bad space",
            "classic-3reel",
            RefundReason.VOID,
            "slot-engine"));
    assertValidationError(() ->
        service.refundGameWager(
            playerId,
            "refund:round-001",
            new BigDecimal("2.50"),
            "round-001",
            "Classic-3Reel",
            RefundReason.VOID,
            "slot-engine"));
    assertValidationError(() ->
        service.refundGameWager(
            playerId,
            "refund:round-001",
            null,
            "round-001",
            "classic-3reel",
            RefundReason.VOID,
            "slot-engine"));
    assertValidationError(() ->
        service.refundGameWager(
            playerId,
            "refund:round-001",
            new BigDecimal("1.999"),
            "round-001",
            "classic-3reel",
            RefundReason.VOID,
            "slot-engine"));
    assertValidationError(() ->
        service.refundGameWager(
            playerId,
            "refund:round-001",
            new BigDecimal("0.00"),
            "round-001",
            "classic-3reel",
            RefundReason.VOID,
            "slot-engine"));
    assertValidationError(() ->
        service.refundGameWager(
            playerId,
            "refund:round-001",
            new BigDecimal("100000000000000000.00"),
            "round-001",
            "classic-3reel",
            RefundReason.VOID,
            "slot-engine"));
    verify(walletTransactionService)
        .refund(
            playerId,
            "refund:round-001",
            new BigDecimal("500000.00"),
            "round-001",
            "classic-3reel",
            RefundReason.VOID,
            "slot-engine");
    org.mockito.Mockito.verifyNoMoreInteractions(walletTransactionService);
  }

  @Test
  @DisplayName("Internal lookup validates inputs and delegates valid lookup")
  void internalLookupValidationAndDelegation() {
    UUID playerId = UUID.randomUUID();
    WalletTransactionResponse expected =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            UUID.randomUUID(),
            TransactionType.WAGER,
            new BigDecimal("2.50"),
            new BigDecimal("97.50"),
            "classic-3reel",
            "round-001",
            UPDATED_AT);
    when(walletTransactionService.getLedgerEntry(
            playerId, "round-001", TransactionType.WAGER, "classic-3reel"))
        .thenReturn(expected);

    assertThat(
            service.getLedgerEntry(
                playerId,
                "round-001",
                TransactionType.WAGER,
                "classic-3reel",
                Set.of("classic-3reel")))
        .isEqualTo(expected);
    assertValidationError(() ->
        service.getLedgerEntry(
            null, "round-001", TransactionType.WAGER, "classic-3reel", Set.of("classic-3reel")));
    assertValidationError(() ->
        service.getLedgerEntry(
            playerId,
            "round-001",
            TransactionType.DEPOSIT,
            "classic-3reel",
            Set.of("classic-3reel")));
    assertValidationError(() ->
        service.getLedgerEntry(
            playerId,
            "bad space",
            TransactionType.WAGER,
            "classic-3reel",
            Set.of("classic-3reel")));
    assertValidationError(() ->
        service.getLedgerEntry(
            playerId,
            "round-001",
            TransactionType.WAGER,
            "Classic-3Reel",
            Set.of("classic-3reel")));
  }

  @Test
  @DisplayName("Lookup service-layer defense denies disallowed or missing allowedGameIds 403")
  void lookupRejectsDisallowedGameAtServiceLayer() {
    UUID playerId = UUID.randomUUID();
    assertThatThrownBy(() ->
            service.getLedgerEntry(
                playerId,
                "round-001",
                TransactionType.WAGER,
                "classic-3reel",
                Set.of("other-game")))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("GAME_ACCESS_DENIED");
        });
    assertThatThrownBy(() ->
            service.getLedgerEntry(
                playerId, "round-001", TransactionType.WAGER, "classic-3reel", null))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex ->
            assertThat(((CasinoException) ex).getErrorCode()).isEqualTo("GAME_ACCESS_DENIED"));
    verifyNoInteractions(walletTransactionService);
  }

  @Test
  @DisplayName("History rejects null player, self-excluded, invalid bounds, and date range")
  void historyValidationBranches() {
    UUID playerId = UUID.randomUUID();
    assertUnauthorized(() -> service.getMyTransactions(null, null, null, null, 0, 20));
    when(playerAccessStatusPort.lookupStatus(playerId))
        .thenReturn(PlayerAccessStatusPort.AccessStatus.SELF_EXCLUDED);
    assertThatThrownBy(() -> service.getMyTransactions(playerId, null, null, null, 0, 20))
        .isInstanceOf(CasinoException.class)
        .satisfies(
            ex -> assertThat(((CasinoException) ex).getErrorCode()).isEqualTo("SELF_EXCLUDED"));
    when(playerAccessStatusPort.lookupStatus(playerId))
        .thenReturn(PlayerAccessStatusPort.AccessStatus.NOT_FOUND);
    assertUnauthorized(() -> service.getMyTransactions(playerId, null, null, null, 0, 20));

    when(playerAccessStatusPort.lookupStatus(playerId))
        .thenReturn(PlayerAccessStatusPort.AccessStatus.ACTIVE);
    assertValidationError(() -> service.getMyTransactions(playerId, null, null, null, -1, 20));
    assertValidationError(() -> service.getMyTransactions(playerId, null, null, null, 0, 0));
    assertValidationError(() -> service.getMyTransactions(playerId, null, null, null, 0, 101));
    Instant from = UPDATED_AT;
    Instant to = UPDATED_AT.minusSeconds(1);
    assertThatThrownBy(() -> service.getMyTransactions(playerId, null, from, to, 0, 20))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(ce.getErrorCode()).isEqualTo("INVALID_DATE_RANGE");
        });
  }

  @Test
  @DisplayName("History returns delegated page and missing wallet is invariant 500")
  void historyDelegatesAndMissingWalletFails() {
    UUID playerId = UUID.randomUUID();
    UUID walletId = UUID.randomUUID();
    Wallet wallet =
        new Wallet(walletId, playerId, new BigDecimal("10.00"), Wallet.CURRENCY_PLAY, UPDATED_AT);
    when(playerAccessStatusPort.lookupStatus(playerId))
        .thenReturn(PlayerAccessStatusPort.AccessStatus.ACTIVE);
    when(walletRepository.findByPlayerId(playerId)).thenReturn(Optional.of(wallet));
    TransactionPageResponse expected = new TransactionPageResponse(List.of(), 0, 20, 0, 0);
    when(walletTransactionService.getTransactions(
            walletId, TransactionType.DEPOSIT, UPDATED_AT, UPDATED_AT, 0, 20))
        .thenReturn(expected);

    assertThat(
            service.getMyTransactions(
                playerId, TransactionType.DEPOSIT, UPDATED_AT, UPDATED_AT, 0, 20))
        .isEqualTo(expected);
    verify(walletTransactionService)
        .getTransactions(walletId, TransactionType.DEPOSIT, UPDATED_AT, UPDATED_AT, 0, 20);

    when(walletRepository.findByPlayerId(playerId)).thenReturn(Optional.empty());
    assertThatThrownBy(() -> service.getMyTransactions(playerId, null, null, null, 0, 20))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Wallet invariant violated");
  }

  private static void assertValidationError(
      org.assertj.core.api.ThrowableAssert.ThrowingCallable callable) {
    assertThatThrownBy(callable)
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(ce.getErrorCode()).isEqualTo("VALIDATION_ERROR");
        });
  }

  private static void assertUnauthorized(
      org.assertj.core.api.ThrowableAssert.ThrowingCallable callable) {
    assertThatThrownBy(callable)
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });
  }
}
