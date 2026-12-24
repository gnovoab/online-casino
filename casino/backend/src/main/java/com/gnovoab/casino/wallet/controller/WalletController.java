package com.gnovoab.casino.wallet.controller;

import com.gnovoab.casino.shared.config.OpenApiConfig;
import com.gnovoab.casino.shared.security.AuthenticatedPlayer;
import com.gnovoab.casino.wallet.domain.TransactionPageResponse;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.WalletMutationRequest;
import com.gnovoab.casino.wallet.domain.WalletResponse;
import com.gnovoab.casino.wallet.domain.WalletTransactionResponse;
import com.gnovoab.casino.wallet.service.WalletService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/wallets/me")
@Tag(name = "Wallets", description = "Authenticated player's play-money wallet")
public class WalletController {

  private final WalletService walletService;

  public WalletController(WalletService walletService) {
    this.walletService = walletService;
  }

  @GetMapping
  @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
  @Operation(
      operationId = "getMyWallet",
      summary = "Get authenticated player's play-money wallet",
      description =
          "Returns the authenticated ACTIVE player's wallet balance exactly as defined by"
              + " WalletResponse. playerId is derived strictly from the verified JWT subject"
              + " (BR-WAL-4); unauthenticated callers receive 401 and self-excluded callers 403"
              + " (AC-WAL-8).")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Current wallet balance"),
    @ApiResponse(responseCode = "401", description = "Missing, invalid, or expired credentials"),
    @ApiResponse(responseCode = "403", description = "Account is blocked due to self-exclusion"),
    @ApiResponse(
        responseCode = "500",
        description = "Internal server error (wallet invariant violated)")
  })
  public ResponseEntity<WalletResponse> getMyWallet(
      @AuthenticationPrincipal @Nullable AuthenticatedPlayer principal) {
    return ResponseEntity.ok(
        walletService.getMyWallet(principal != null ? principal.playerId() : null));
  }

  @PostMapping("/deposits")
  @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
  @Operation(
      operationId = "depositFunds",
      summary = "Deposit play-money into wallet",
      description =
          "Credits play-money to the authenticated player's wallet under players->wallets locks"
              + " (ADR-002). Requires an Idempotency-Key header (8-128 chars): replay with the"
              + " same key+payload within 24h returns the original 200 response; same key with"
              + " a different payload returns 409 IDEMPOTENCY_KEY_CONFLICT (AC-WAL-1/2/9).")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Deposit applied (or replayed idempotently)"),
    @ApiResponse(
        responseCode = "400",
        description = "Validation error (amount or Idempotency-Key)"),
    @ApiResponse(responseCode = "401", description = "Missing, invalid, or expired credentials"),
    @ApiResponse(responseCode = "403", description = "Account is blocked due to self-exclusion"),
    @ApiResponse(
        responseCode = "409",
        description = "Idempotency-Key reused with different payload"),
    @ApiResponse(
        responseCode = "429",
        description = "Rate limit exceeded (30 req/min per player; RATE_LIMIT_EXCEEDED)"),
    @ApiResponse(
        responseCode = "503",
        description =
            "Retryable lock failure (lock timeout/deadlock): nothing was applied; retry with"
                + " the same Idempotency-Key"),
    @ApiResponse(
        responseCode = "500",
        description = "Internal server error (wallet invariant violated)")
  })
  public ResponseEntity<WalletTransactionResponse> deposit(
      @AuthenticationPrincipal @Nullable AuthenticatedPlayer principal,
      @RequestHeader(value = "Idempotency-Key", required = false) @Nullable String idempotencyKey,
      @Valid @RequestBody WalletMutationRequest request) {
    return ResponseEntity.ok(
        walletService.deposit(
            principal != null ? principal.playerId() : null, idempotencyKey, request.amount()));
  }

  @PostMapping("/withdrawals")
  @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
  @Operation(
      operationId = "withdrawFunds",
      summary = "Withdraw play-money from wallet",
      description =
          "Debits play-money from the authenticated player's wallet under players->wallets locks"
              + " (ADR-002). Requires an Idempotency-Key header (8-128 chars) and sufficient"
              + " balance: replay with the same key+payload within 24h returns the original 200"
              + " response; same key with a different payload returns 409"
              + " IDEMPOTENCY_KEY_CONFLICT (AC-WAL-3/4/8/9, AC-SE-8). Insufficient funds returns"
              + " 422 INSUFFICIENT_FUNDS and leaves the balance unchanged.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Withdrawal applied (or replayed idempotently)"),
    @ApiResponse(
        responseCode = "400",
        description = "Validation error (amount or Idempotency-Key)"),
    @ApiResponse(responseCode = "401", description = "Missing, invalid, or expired credentials"),
    @ApiResponse(responseCode = "403", description = "Account is blocked due to self-exclusion"),
    @ApiResponse(
        responseCode = "409",
        description = "Idempotency-Key reused with different payload"),
    @ApiResponse(
        responseCode = "422",
        description = "INSUFFICIENT_FUNDS: requested withdrawal exceeds available balance"),
    @ApiResponse(
        responseCode = "429",
        description = "Rate limit exceeded (30 req/min per player; RATE_LIMIT_EXCEEDED)"),
    @ApiResponse(
        responseCode = "503",
        description =
            "Retryable lock failure (lock timeout/deadlock): nothing was applied; retry with"
                + " the same Idempotency-Key"),
    @ApiResponse(
        responseCode = "500",
        description = "Internal server error (wallet invariant violated)")
  })
  public ResponseEntity<WalletTransactionResponse> withdraw(
      @AuthenticationPrincipal @Nullable AuthenticatedPlayer principal,
      @RequestHeader(value = "Idempotency-Key", required = false) @Nullable String idempotencyKey,
      @Valid @RequestBody WalletMutationRequest request) {
    return ResponseEntity.ok(
        walletService.withdraw(
            principal != null ? principal.playerId() : null, idempotencyKey, request.amount()));
  }

  @GetMapping("/transactions")
  @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
  @Operation(
      operationId = "listMyTransactions",
      summary = "List paginated wallet transaction history",
      description =
          "Returns the authenticated ACTIVE player's immutable ledger entries ordered newest-first"
              + " (createdAt DESC, then id DESC), optionally filtered by type, inclusive UTC"
              + " from/to range, and paginated by page/pageSize (max 100). from > to returns 400"
              + " INVALID_DATE_RANGE.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Paginated transaction history"),
    @ApiResponse(responseCode = "400", description = "Validation or invalid date range error"),
    @ApiResponse(responseCode = "401", description = "Missing, invalid, or expired credentials"),
    @ApiResponse(responseCode = "403", description = "Account is blocked due to self-exclusion")
  })
  public ResponseEntity<TransactionPageResponse> listMyTransactions(
      @AuthenticationPrincipal @Nullable AuthenticatedPlayer principal,
      @RequestParam(value = "type", required = false) @Nullable TransactionType type,
      @RequestParam(value = "from", required = false)
          @Nullable
          @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          Instant from,
      @RequestParam(value = "to", required = false)
          @Nullable
          @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          Instant to,
      @RequestParam(value = "page", defaultValue = "0") int page,
      @RequestParam(value = "pageSize", defaultValue = "20") int pageSize) {
    return ResponseEntity.ok(
        walletService.getMyTransactions(
            principal != null ? principal.playerId() : null, type, from, to, page, pageSize));
  }
}
