package com.gnovoab.casino.wallet.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.AuthenticatedPlayer;
import com.gnovoab.casino.wallet.domain.TransactionPageResponse;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.WalletMutationRequest;
import com.gnovoab.casino.wallet.domain.WalletResponse;
import com.gnovoab.casino.wallet.domain.WalletTransactionResponse;
import com.gnovoab.casino.wallet.service.WalletService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@DisplayName("WalletController Unit Tests")
class WalletControllerTest {

  private WalletService walletService;
  private WalletController controller;

  @BeforeEach
  void setUp() {
    walletService = mock(WalletService.class);
    controller = new WalletController(walletService);
  }

  @Test
  @DisplayName("AC-3.1: getMyWallet returns 200 with the service wallet for the JWT principal")
  void getMyWalletReturns200WithWallet() {
    UUID playerId = UUID.randomUUID();
    AuthenticatedPlayer principal = new AuthenticatedPlayer(playerId, "jane_doe");
    WalletResponse expected =
        new WalletResponse(
            UUID.randomUUID(),
            playerId,
            new BigDecimal("250.00"),
            "PLAY",
            Instant.parse("2026-12-11T10:20:00Z"));
    when(walletService.getMyWallet(playerId)).thenReturn(expected);

    ResponseEntity<WalletResponse> response = controller.getMyWallet(principal);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isEqualTo(expected);
    verify(walletService).getMyWallet(playerId);
  }

  @Test
  @DisplayName("Null principal delegates a null player id so the service fails closed with 401")
  void getMyWalletWithNullPrincipalDelegatesNullPlayerId() {
    when(walletService.getMyWallet(null))
        .thenThrow(
            new CasinoException(
                HttpStatus.UNAUTHORIZED,
                "UNAUTHORIZED",
                "Unauthorized",
                "Missing, invalid, or expired authentication credentials."));

    assertThatThrownBy(() -> controller.getMyWallet(null))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });

    verify(walletService).getMyWallet(null);
  }

  @Test
  @DisplayName("AC-WAL-1: deposit returns 200 and forwards principal id, key, and amount")
  void depositReturns200AndForwardsArguments() {
    UUID playerId = UUID.randomUUID();
    AuthenticatedPlayer principal = new AuthenticatedPlayer(playerId, "jane_doe");
    WalletTransactionResponse expected =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            UUID.randomUUID(),
            TransactionType.DEPOSIT,
            new BigDecimal("250.00"),
            new BigDecimal("250.00"),
            null,
            null,
            Instant.parse("2026-12-11T10:20:00Z"));
    when(walletService.deposit(playerId, "key-12345678", new BigDecimal("250.00")))
        .thenReturn(expected);

    ResponseEntity<WalletTransactionResponse> response =
        controller.deposit(
            principal, "key-12345678", new WalletMutationRequest(new BigDecimal("250.00")));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isEqualTo(expected);
    verify(walletService).deposit(playerId, "key-12345678", new BigDecimal("250.00"));
  }

  @Test
  @DisplayName("Deposit with null principal delegates null id so the service fails closed with 401")
  void depositWithNullPrincipalDelegatesNullPlayerId() {
    when(walletService.deposit(null, "key-12345678", new BigDecimal("250.00")))
        .thenThrow(
            new CasinoException(
                HttpStatus.UNAUTHORIZED,
                "UNAUTHORIZED",
                "Unauthorized",
                "Missing, invalid, or expired authentication credentials."));

    assertThatThrownBy(() ->
            controller.deposit(
                null, "key-12345678", new WalletMutationRequest(new BigDecimal("250.00"))))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });

    verify(walletService).deposit(null, "key-12345678", new BigDecimal("250.00"));
  }

  @Test
  @DisplayName("AC-WAL-3: withdraw returns 200 and forwards principal id, key, and amount")
  void withdrawReturns200AndForwardsArguments() {
    UUID playerId = UUID.randomUUID();
    AuthenticatedPlayer principal = new AuthenticatedPlayer(playerId, "jane_doe");
    WalletTransactionResponse expected =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            UUID.randomUUID(),
            TransactionType.WITHDRAWAL,
            new BigDecimal("60.00"),
            new BigDecimal("40.00"),
            null,
            null,
            Instant.parse("2026-12-11T10:20:00Z"));
    when(walletService.withdraw(playerId, "key-12345678", new BigDecimal("60.00")))
        .thenReturn(expected);

    ResponseEntity<WalletTransactionResponse> response =
        controller.withdraw(
            principal, "key-12345678", new WalletMutationRequest(new BigDecimal("60.00")));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isEqualTo(expected);
    verify(walletService).withdraw(playerId, "key-12345678", new BigDecimal("60.00"));
  }

  @Test
  @DisplayName("Withdrawal with null principal delegates null id so the service fails 401")
  void withdrawWithNullPrincipalDelegatesNullPlayerId() {
    when(walletService.withdraw(null, "key-12345678", new BigDecimal("60.00")))
        .thenThrow(
            new CasinoException(
                HttpStatus.UNAUTHORIZED,
                "UNAUTHORIZED",
                "Unauthorized",
                "Missing, invalid, or expired authentication credentials."));

    assertThatThrownBy(() ->
            controller.withdraw(
                null, "key-12345678", new WalletMutationRequest(new BigDecimal("60.00"))))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });

    verify(walletService).withdraw(null, "key-12345678", new BigDecimal("60.00"));
  }

  @Test
  @DisplayName("AC-WG-10: listMyTransactions forwards filters/pagination and returns page")
  void listMyTransactionsDelegates() {
    UUID playerId = UUID.randomUUID();
    AuthenticatedPlayer principal = new AuthenticatedPlayer(playerId, "jane_doe");
    TransactionPageResponse expected = new TransactionPageResponse(List.of(), 0, 20, 0, 0);
    Instant from = Instant.parse("2026-12-10T00:00:00Z");
    Instant to = Instant.parse("2026-12-11T00:00:00Z");
    when(walletService.getMyTransactions(playerId, TransactionType.WAGER, from, to, 0, 20))
        .thenReturn(expected);

    ResponseEntity<TransactionPageResponse> response =
        controller.listMyTransactions(principal, TransactionType.WAGER, from, to, 0, 20);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isEqualTo(expected);
    verify(walletService).getMyTransactions(playerId, TransactionType.WAGER, from, to, 0, 20);
  }

  @Test
  @DisplayName("listMyTransactions with null principal delegates null player id")
  void listMyTransactionsNullPrincipalDelegatesNull() {
    when(walletService.getMyTransactions(null, null, null, null, 0, 20))
        .thenReturn(new TransactionPageResponse(List.of(), 0, 20, 0, 0));

    ResponseEntity<TransactionPageResponse> response =
        controller.listMyTransactions(null, null, null, null, 0, 20);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    verify(walletService).getMyTransactions(null, null, null, null, 0, 20);
  }
}
