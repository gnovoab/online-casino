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
import com.gnovoab.casino.wallet.domain.Wallet;
import com.gnovoab.casino.wallet.domain.WalletResponse;
import com.gnovoab.casino.wallet.domain.WalletTransactionResponse;
import com.gnovoab.casino.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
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
    service = new WalletService(walletRepository, playerAccessStatusPort, walletTransactionService);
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
}
