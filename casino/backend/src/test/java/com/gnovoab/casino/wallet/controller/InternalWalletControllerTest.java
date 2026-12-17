package com.gnovoab.casino.wallet.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.AuthenticatedService;
import com.gnovoab.casino.wallet.domain.InternalWalletMutationRequest;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.WalletTransactionResponse;
import com.gnovoab.casino.wallet.service.WalletService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

@DisplayName("InternalWalletController Pre-DB Guard Unit Tests (AC-WG-14, TM-H2)")
class InternalWalletControllerTest {

  private WalletService walletService;
  private InternalWalletController controller;

  @BeforeEach
  void setUp() {
    walletService = mock(WalletService.class);
    controller = new InternalWalletController(walletService);
  }

  @Test
  @DisplayName(
      "Unauthorized gameId on WAGER fails 403 GAME_ACCESS_DENIED before any service/DB call")
  void unauthorizedGameIdWagerRejectedBeforeService() {
    var auth = authentication(Set.of("classic-3reel"));
    InternalWalletMutationRequest request =
        new InternalWalletMutationRequest(new BigDecimal("2.50"), "blackjack", "round-001");

    assertThatThrownBy(() ->
            controller.debitGameWager(UUID.randomUUID(), "wager:round-001", null, request, auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("GAME_ACCESS_DENIED");
          assertThat(ce.getTitle()).isEqualTo("Game Access Denied");
          assertThat(ce.isClearRefreshCookie()).isFalse();
        });
    verifyNoInteractions(walletService);
  }

  @Test
  @DisplayName("Unauthorized gameId on PAYOUT fails 403 GAME_ACCESS_DENIED before service call")
  void unauthorizedGameIdPayoutRejectedBeforeService() {
    var auth = authentication(Set.of("classic-3reel"));
    InternalWalletMutationRequest request =
        new InternalWalletMutationRequest(new BigDecimal("12.50"), "blackjack", "round-001");

    assertThatThrownBy(() ->
            controller.creditGamePayout(UUID.randomUUID(), "payout:round-001", null, request, auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("GAME_ACCESS_DENIED");
        });
    verifyNoInteractions(walletService);
  }

  @Test
  @DisplayName("Unauthorized gameId on lookup fails 403 GAME_ACCESS_DENIED before service call")
  void unauthorizedGameIdLookupRejectedBeforeService() {
    var auth = authentication(Set.of("classic-3reel"));

    assertThatThrownBy(() ->
            controller.getLedgerEntry(
                UUID.randomUUID(), "round-001", TransactionType.WAGER, "blackjack", null, auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
          assertThat(ce.getErrorCode()).isEqualTo("GAME_ACCESS_DENIED");
        });
    verifyNoInteractions(walletService);
  }

  @Test
  @DisplayName("Lookup regex/type validation fails 400 VALIDATION_ERROR before service call")
  void lookupValidationPrecedesService() {
    var auth = authentication(Set.of("classic-3reel"));

    assertThatThrownBy(() ->
            controller.getLedgerEntry(
                UUID.randomUUID(), "round 001", TransactionType.WAGER, "classic-3reel", null, auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(ce.getErrorCode()).isEqualTo("VALIDATION_ERROR");
        });

    assertThatThrownBy(() ->
            controller.getLedgerEntry(
                UUID.randomUUID(), "round-001", TransactionType.WAGER, "Classic-3Reel", null, auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(ce.getErrorCode()).isEqualTo("VALIDATION_ERROR");
        });

    assertThatThrownBy(() ->
            controller.getLedgerEntry(
                UUID.randomUUID(),
                "round-001",
                TransactionType.DEPOSIT,
                "classic-3reel",
                null,
                auth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(ce.getErrorCode()).isEqualTo("VALIDATION_ERROR");
        });
    verifyNoInteractions(walletService);
  }

  @Test
  @DisplayName("Authorized WAGER delegates to WalletService with authenticated serviceId")
  void authorizedWagerDelegates() {
    UUID playerId = UUID.randomUUID();
    var auth = authentication(Set.of("classic-3reel"));
    InternalWalletMutationRequest request =
        new InternalWalletMutationRequest(new BigDecimal("2.50"), "classic-3reel", "round-001");
    WalletTransactionResponse response =
        new WalletTransactionResponse(
            UUID.randomUUID(),
            UUID.randomUUID(),
            TransactionType.WAGER,
            new BigDecimal("2.50"),
            new BigDecimal("97.50"),
            "classic-3reel",
            "round-001",
            Instant.parse("2026-12-16T10:00:00Z"));
    when(walletService.debitGameWager(
            playerId,
            "wager:round-001",
            new BigDecimal("2.50"),
            "round-001",
            "classic-3reel",
            "slot-engine"))
        .thenReturn(response);

    var result = controller.debitGameWager(playerId, "wager:round-001", null, request, auth);

    assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(result.getBody()).isEqualTo(response);
    verify(walletService)
        .debitGameWager(
            playerId,
            "wager:round-001",
            new BigDecimal("2.50"),
            "round-001",
            "classic-3reel",
            "slot-engine");
  }

  @Test
  @DisplayName("Missing authentication fails closed with 401 UNAUTHORIZED before service call")
  void missingAuthenticationFailsClosed() {
    InternalWalletMutationRequest request =
        new InternalWalletMutationRequest(new BigDecimal("2.50"), "classic-3reel", "round-001");
    Authentication noPrincipalAuth = mock(Authentication.class);
    assertThatThrownBy(() ->
            controller.debitGameWager(
                UUID.randomUUID(), "wager:round-001", null, request, noPrincipalAuth))
        .isInstanceOf(CasinoException.class)
        .satisfies(ex -> {
          CasinoException ce = (CasinoException) ex;
          assertThat(ce.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
          assertThat(ce.getErrorCode()).isEqualTo("UNAUTHORIZED");
        });
    verifyNoInteractions(walletService);
  }

  private static UsernamePasswordAuthenticationToken authentication(Set<String> allowedGameIds) {
    AuthenticatedService principal =
        new AuthenticatedService(
            "slot-engine",
            UUID.randomUUID().toString(),
            allowedGameIds,
            new BigDecimal("1000.00"),
            new BigDecimal("250000.00"));
    return new UsernamePasswordAuthenticationToken(principal, null, List.of());
  }
}
