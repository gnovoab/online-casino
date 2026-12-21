package com.gnovoab.casino.wallet.controller;

import com.gnovoab.casino.shared.config.OpenApiConfig;
import com.gnovoab.casino.shared.error.CasinoException;
import com.gnovoab.casino.shared.security.AuthenticatedService;
import com.gnovoab.casino.wallet.config.WalletProperties;
import com.gnovoab.casino.wallet.domain.InternalRefundRequest;
import com.gnovoab.casino.wallet.domain.InternalWalletMutationRequest;
import com.gnovoab.casino.wallet.domain.TransactionType;
import com.gnovoab.casino.wallet.domain.WalletTransactionResponse;
import com.gnovoab.casino.wallet.service.WalletService;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
// Not mapped at all when internal services are disabled (uat route inventory, board #241).
@ConditionalOnProperty(
    name = "casino.security.internal-services.enabled",
    havingValue = "true",
    matchIfMissing = true)
@RequestMapping("/v1/internal/wallets/{playerId}")
@Tag(
    name = "InternalWallets",
    description =
        "Service-to-service play-money wallet WAGER, PAYOUT, and read-only reconciliation lookup (ROLE_GAME_SERVICE, Cache-Control: no-store, no CORS)")
public class InternalWalletController {

  private final WalletService walletService;
  private final WalletProperties walletProperties;

  public InternalWalletController(WalletService walletService, WalletProperties walletProperties) {
    this.walletService = walletService;
    this.walletProperties = walletProperties;
  }

  @PostMapping("/wagers")
  @SecurityRequirement(name = OpenApiConfig.INTERNAL_SERVICE_BEARER_AUTH_SCHEME)
  @Operation(
      operationId = "debitGameWager",
      summary = "Debit a play-money game wager from a player's wallet",
      description =
          "Atomically debits a play-money WAGER (0.01–10,000.00 PLAY global bound, or tighter per-service maxWagerAmount ceiling, scale <= 2) "
              + "from the target player's wallet inside a single ACID transaction locking players (FOR UPDATE) before wallets (FOR UPDATE) (ADR-002). "
              + "Pre-DB validation & authorization: malformed playerId UUIDs, missing/malformed Idempotency-Key headers, or payload/ceiling violations return 400 VALIDATION_ERROR. "
              + "Service gameId allowlist checks execute before any DB access and reject unauthorized gameIds with 403 GAME_ACCESS_DENIED. "
              + "Idempotent & permanent replay: replaying an already-committed WAGER with the same (walletId, externalReferenceId, WAGER) and identical (amount, gameId) "
              + "returns 200 OK with the original settled receipt both within 24 hours (idempotency_records) and permanently after 24 hours (ledger_entries), "
              + "even if the player subsequently self-excluded. "
              + "Fail-closed compliance: any new WAGER for a SELF_EXCLUDED player is rejected with 403 Forbidden (SELF_EXCLUDED) with no balance change and no browser cookie headers. "
              + "Response headers & CORS: all responses (200, 4xx, 5xx) emit Cache-Control: no-store and never emit Access-Control-Allow-* CORS headers. "
              + "Rate-limited per serviceId under a dedicated WAGER budget.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Wager debited (or replayed idempotently with original settled receipt)"),
    @ApiResponse(
        responseCode = "400",
        description =
            "Validation error (amount, Idempotency-Key, gameId, externalReferenceId, or per-service ceiling)"),
    @ApiResponse(
        responseCode = "401",
        description = "Missing, invalid, or expired internal service JWT"),
    @ApiResponse(
        responseCode = "403",
        description =
            "GAME_ACCESS_DENIED (unauthorized gameId), FORBIDDEN (disabled chain), or SELF_EXCLUDED (new wager for excluded player)"),
    @ApiResponse(responseCode = "404", description = "Player not found"),
    @ApiResponse(
        responseCode = "409",
        description = "IDEMPOTENCY_KEY_CONFLICT or EXTERNAL_REFERENCE_CONFLICT"),
    @ApiResponse(responseCode = "413", description = "Payload too large (> 8 KB)"),
    @ApiResponse(responseCode = "422", description = "INSUFFICIENT_FUNDS"),
    @ApiResponse(
        responseCode = "429",
        description = "Rate limit exceeded (per-service WAGER budget)"),
    @ApiResponse(
        responseCode = "503",
        description = "Service unavailable (lock timeout, deadlock, or bulkhead saturation)")
  })
  public ResponseEntity<WalletTransactionResponse> debitGameWager(
      @Parameter(
              description = "UUID of the target player whose PLAY wallet is being mutated",
              required = true)
          @PathVariable("playerId")
          UUID playerId,
      @Parameter(
              description =
                  "Deterministic idempotency key (8-128 printable non-whitespace ASCII chars)",
              required = true)
          @RequestHeader(name = "Idempotency-Key", required = true)
          @Pattern(
              regexp = "^[\\x21-\\x7E]{8,128}$",
              message = "Idempotency-Key must be 8-128 printable non-whitespace ASCII characters")
          @Nullable String idempotencyKey,
      @Parameter(description = "Optional correlation ID for distributed tracing", required = false)
          @RequestHeader(name = "X-Correlation-Id", required = false)
          @Nullable String correlationId,
      @Valid @RequestBody InternalWalletMutationRequest request,
      Authentication authentication) {

    AuthenticatedService principal = requireServicePrincipal(authentication);
    validateIdempotencyKey(idempotencyKey);
    String validIdempotencyKey = java.util.Objects.requireNonNull(idempotencyKey);
    validateMutationRequest(request);
    validateAmountBounds(request.amount(), walletProperties.maxWagerAmount());
    requireAllowedGame(principal, request.gameId());
    enforceServiceCap(request.amount(), principal.maxWagerAmount());

    WalletTransactionResponse response =
        walletService.debitGameWager(
            playerId,
            validIdempotencyKey,
            request.amount(),
            request.externalReferenceId(),
            request.gameId(),
            principal.serviceId());

    return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(response);
  }

  @PostMapping("/payouts")
  @SecurityRequirement(name = OpenApiConfig.INTERNAL_SERVICE_BEARER_AUTH_SCHEME)
  @Operation(
      operationId = "creditGamePayout",
      summary = "Credit a play-money game payout to a player's wallet",
      description =
          "Atomically credits a play-money PAYOUT (0.01–1,000,000.00 PLAY global bound, or tighter per-service maxPayoutAmount ceiling, scale <= 2) "
              + "to the target player's wallet inside a single ACID transaction locking players (FOR UPDATE) before wallets (FOR UPDATE) (ADR-002). "
              + "Pre-DB validation & authorization: malformed playerId UUIDs, missing/malformed Idempotency-Key headers, or payload/ceiling violations return 400 VALIDATION_ERROR. "
              + "Service gameId allowlist checks execute before any DB access and reject unauthorized gameIds with 403 GAME_ACCESS_DENIED. "
              + "Zero-win rounds: losing rounds with totalWin == 0.00 MUST NOT call /payouts; amount <= 0 is rejected with 400 VALIDATION_ERROR. "
              + "Prior-wager invariant: requires a previously settled WAGER ledger entry for (walletId, externalReferenceId). "
              + "Unbacked payouts are rejected with 422 WAGER_NOT_FOUND; payouts whose gameId differs from the prior WAGER's gameId are rejected with 409 GAME_MISMATCH. "
              + "Mid-round self-exclusion settlement: once the prior settled WAGER is verified, PAYOUT succeeds (200 OK) for ACTIVE players, "
              + "and for SELF_EXCLUDED players provided the prior WAGER is within the configured settlement window (default 48h), "
              + "without altering player.status. If the player is SELF_EXCLUDED and the prior WAGER is older than the settlement window, "
              + "PAYOUT is rejected with 422 PAYOUT_WINDOW_EXPIRED. "
              + "Idempotent & permanent replay: replaying an already-committed PAYOUT with identical (walletId, externalReferenceId, PAYOUT, amount, gameId) "
              + "returns 200 OK with the original settled receipt both within 24 hours and permanently after 24 hours. "
              + "Idempotency-Key MUST be distinct from the WAGER's Idempotency-Key for the same round. "
              + "Response headers & CORS: all responses (200, 4xx, 5xx) emit Cache-Control: no-store and never emit Access-Control-Allow-* CORS headers. "
              + "Rate-limited per serviceId under a separate PAYOUT budget isolated from WAGER.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Payout credited (or replayed idempotently with original settled receipt)"),
    @ApiResponse(
        responseCode = "400",
        description =
            "Validation error (amount, Idempotency-Key, gameId, externalReferenceId, or per-service ceiling)"),
    @ApiResponse(
        responseCode = "401",
        description = "Missing, invalid, or expired internal service JWT"),
    @ApiResponse(
        responseCode = "403",
        description =
            "GAME_ACCESS_DENIED (unauthorized gameId), FORBIDDEN (disabled chain or ineligible player status)"),
    @ApiResponse(responseCode = "404", description = "Player not found"),
    @ApiResponse(
        responseCode = "409",
        description = "IDEMPOTENCY_KEY_CONFLICT, EXTERNAL_REFERENCE_CONFLICT, or GAME_MISMATCH"),
    @ApiResponse(responseCode = "413", description = "Payload too large (> 8 KB)"),
    @ApiResponse(responseCode = "422", description = "WAGER_NOT_FOUND or PAYOUT_WINDOW_EXPIRED"),
    @ApiResponse(
        responseCode = "429",
        description = "Rate limit exceeded (per-service PAYOUT budget)"),
    @ApiResponse(
        responseCode = "503",
        description = "Service unavailable (lock timeout, deadlock, or bulkhead saturation)")
  })
  public ResponseEntity<WalletTransactionResponse> creditGamePayout(
      @Parameter(
              description = "UUID of the target player whose PLAY wallet is being mutated",
              required = true)
          @PathVariable("playerId")
          UUID playerId,
      @Parameter(
              description =
                  "Deterministic idempotency key (8-128 printable non-whitespace ASCII chars)",
              required = true)
          @RequestHeader(name = "Idempotency-Key", required = true)
          @Pattern(
              regexp = "^[\\x21-\\x7E]{8,128}$",
              message = "Idempotency-Key must be 8-128 printable non-whitespace ASCII characters")
          @Nullable String idempotencyKey,
      @Parameter(description = "Optional correlation ID for distributed tracing", required = false)
          @RequestHeader(name = "X-Correlation-Id", required = false)
          @Nullable String correlationId,
      @Valid @RequestBody InternalWalletMutationRequest request,
      Authentication authentication) {

    AuthenticatedService principal = requireServicePrincipal(authentication);
    validateIdempotencyKey(idempotencyKey);
    String validIdempotencyKey = java.util.Objects.requireNonNull(idempotencyKey);
    validateMutationRequest(request);
    validateAmountBounds(request.amount(), walletProperties.maxPayoutAmount());
    requireAllowedGame(principal, request.gameId());
    enforceServiceCap(request.amount(), principal.maxPayoutAmount());

    WalletTransactionResponse response =
        walletService.creditGamePayout(
            playerId,
            validIdempotencyKey,
            request.amount(),
            request.externalReferenceId(),
            request.gameId(),
            principal.serviceId());

    return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(response);
  }

  @PostMapping("/refunds")
  @SecurityRequirement(name = OpenApiConfig.INTERNAL_SERVICE_BEARER_AUTH_SCHEME)
  @Operation(
      operationId = "refundGameWager",
      summary = "Credit a capped play-money refund for a voided selection or rejected wager",
      description =
          "Atomically credits a REFUND (>= 0.01, scale <= 2, capped by priorWager.amount) for an existing settled WAGER, "
              + "locking players (FOR UPDATE) before wallets (FOR UPDATE) (ADR-007). "
              + "Pre-DB validation & authorization: malformed playerId, missing/malformed Idempotency-Key, "
              + "invalid reason/amount/gameId/externalReferenceId return 400 VALIDATION_ERROR; "
              + "allowedGameIds is checked strictly before any DB access (403 GAME_ACCESS_DENIED). "
              + "Mutual exclusion: PAYOUT and REFUND cannot both settle a reference (409 SETTLEMENT_CONFLICT). "
              + "Refunds are permitted for ACTIVE players and SELF_EXCLUDED players within the configured settlement window "
              + "(422 REFUND_WINDOW_EXPIRED when exceeded); reason is persisted internally and never returned in the response.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Refund credited (or replayed idempotently)"),
    @ApiResponse(responseCode = "400", description = "Validation error"),
    @ApiResponse(
        responseCode = "401",
        description = "Missing, invalid, or expired internal service JWT"),
    @ApiResponse(
        responseCode = "403",
        description = "GAME_ACCESS_DENIED, FORBIDDEN, or ineligible status"),
    @ApiResponse(responseCode = "404", description = "Player not found"),
    @ApiResponse(
        responseCode = "409",
        description =
            "IDEMPOTENCY_KEY_CONFLICT, EXTERNAL_REFERENCE_CONFLICT, GAME_MISMATCH, or SETTLEMENT_CONFLICT"),
    @ApiResponse(responseCode = "413", description = "Payload too large (> 8 KB)"),
    @ApiResponse(
        responseCode = "422",
        description = "WAGER_NOT_FOUND, REFUND_EXCEEDS_WAGER, or REFUND_WINDOW_EXPIRED"),
    @ApiResponse(
        responseCode = "429",
        description = "Rate limit exceeded (per-service REFUND budget)"),
    @ApiResponse(
        responseCode = "503",
        description = "Service unavailable (lock timeout, deadlock, or bulkhead saturation)")
  })
  public ResponseEntity<WalletTransactionResponse> refundGameWager(
      @Parameter(
              description = "UUID of the target player whose PLAY wallet is being mutated",
              required = true)
          @PathVariable("playerId")
          UUID playerId,
      @Parameter(
              description =
                  "Deterministic idempotency key (8-128 printable non-whitespace ASCII chars)",
              required = true)
          @RequestHeader(name = "Idempotency-Key", required = true)
          @Pattern(
              regexp = "^[\\x21-\\x7E]{8,128}$",
              message = "Idempotency-Key must be 8-128 printable non-whitespace ASCII characters")
          @Nullable String idempotencyKey,
      @Parameter(description = "Optional correlation ID for distributed tracing", required = false)
          @RequestHeader(name = "X-Correlation-Id", required = false)
          @Nullable String correlationId,
      @Valid @RequestBody InternalRefundRequest request,
      Authentication authentication) {

    AuthenticatedService principal = requireServicePrincipal(authentication);
    validateIdempotencyKey(idempotencyKey);
    String validIdempotencyKey = java.util.Objects.requireNonNull(idempotencyKey);
    validateRefundRequest(request);
    validateAmountBounds(request.amount(), MAX_REFUND_AMOUNT);
    requireAllowedGame(principal, request.gameId());

    WalletTransactionResponse response =
        walletService.refundGameWager(
            playerId,
            validIdempotencyKey,
            request.amount(),
            request.externalReferenceId(),
            request.gameId(),
            request.reason(),
            principal.serviceId());

    return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(response);
  }

  @GetMapping("/ledger-entries")
  @SecurityRequirement(name = OpenApiConfig.INTERNAL_SERVICE_BEARER_AUTH_SCHEME)
  @Operation(
      operationId = "getInternalWalletLedgerEntry",
      summary = "Look up a settled play-money game ledger entry (read-only reconciliation)",
      description =
          "Read-only reconciliation lookup of a single settled WAGER or PAYOUT ledger entry by (playerId, externalReferenceId, type, gameId) (ADR-006 D3). "
              + "Purpose (no surprise late debits): enables game-service reconciliation sweepers to deterministically resolve WAGER_UNKNOWN timeouts "
              + "(200 OK -> complete RNG and settle; 404 LEDGER_ENTRY_NOT_FOUND -> transition round to FAILED without debiting) "
              + "instead of blindly re-POSTing POST /wagers. "
              + "Lock-free read: executes under @Transactional(readOnly = true) with zero FOR UPDATE row locks, "
              + "resolving via wallets(player_id) and uq_ledger_entries_wallet_ext_ref_type. "
              + "No Idempotency-Key header is required. "
              + "Pre-DB validation & authorization: malformed playerId UUIDs, missing/invalid query parameters, "
              + "or unsupported type values (such as DEPOSIT or WITHDRAWAL) return 400 VALIDATION_ERROR. "
              + "gameId is checked against the authenticated service's exact allowedGameIds strictly before any DB access (403 GAME_ACCESS_DENIED). "
              + "Leak-free 404 isolation: returns 404 PLAYER_NOT_FOUND if playerId does not exist, "
              + "and 404 LEDGER_ENTRY_NOT_FOUND if no settled entry matches (walletId, externalReferenceId, type, gameId) "
              + "including when an entry exists under a different gameId (never disclosing cross-game or cross-service metadata). "
              + "Response headers & CORS: all responses (200, 4xx, 5xx) emit Cache-Control: no-store, X-Correlation-Id, "
              + "and never emit Access-Control-Allow-* CORS headers. "
              + "Rate-limited per serviceId under a separate LOOKUP budget (600 req/min, isolated from WAGER and PAYOUT).")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Settled game ledger entry found"),
    @ApiResponse(
        responseCode = "400",
        description =
            "Validation error (malformed playerId, missing/invalid query params, unsupported type)"),
    @ApiResponse(
        responseCode = "401",
        description = "Missing, invalid, or expired internal service JWT"),
    @ApiResponse(
        responseCode = "403",
        description = "GAME_ACCESS_DENIED (unauthorized gameId) or FORBIDDEN (disabled chain)"),
    @ApiResponse(
        responseCode = "404",
        description = "PLAYER_NOT_FOUND or LEDGER_ENTRY_NOT_FOUND (leak-free)"),
    @ApiResponse(
        responseCode = "429",
        description = "Rate limit exceeded (per-service LOOKUP budget)"),
    @ApiResponse(responseCode = "503", description = "Service unavailable")
  })
  public ResponseEntity<WalletTransactionResponse> getLedgerEntry(
      @Parameter(description = "UUID of the target player", required = true)
          @PathVariable("playerId")
          UUID playerId,
      @Parameter(description = "Stable game-side round or bet-leg identifier", required = true)
          @RequestParam(name = "externalReferenceId")
          @NotNull
          @Pattern(
              regexp = "^[A-Za-z0-9._:/-]{1,128}$",
              message = "externalReferenceId must match ^[A-Za-z0-9._:/-]{1,128}$")
          String externalReferenceId,
      @Parameter(
              description = "Game ledger transaction type to look up (WAGER or PAYOUT only)",
              required = true)
          @RequestParam(name = "type")
          @NotNull
          TransactionType type,
      @Parameter(description = "Lowercase kebab-case game identifier", required = true)
          @RequestParam(name = "gameId")
          @NotNull
          @Pattern(
              regexp = "^[a-z0-9][a-z0-9-]{0,63}$",
              message = "gameId must be lowercase kebab-case, 1-64 chars")
          String gameId,
      @Parameter(description = "Optional correlation ID for distributed tracing", required = false)
          @RequestHeader(name = "X-Correlation-Id", required = false)
          @Nullable String correlationId,
      Authentication authentication) {

    AuthenticatedService principal = requireServicePrincipal(authentication);
    requireMatch(
        externalReferenceId,
        EXTERNAL_REFERENCE_PATTERN,
        "externalReferenceId must match ^[A-Za-z0-9._:/-]{1,128}$");
    requireMatch(gameId, GAME_ID_PATTERN, "gameId must be lowercase kebab-case, 1-64 chars");

    // Validate type is WAGER or PAYOUT only
    if (type != TransactionType.WAGER && type != TransactionType.PAYOUT) {
      throw new CasinoException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_ERROR",
          "Validation Failed",
          "Lookup type must be WAGER or PAYOUT.");
    }
    requireAllowedGame(principal, gameId);

    WalletTransactionResponse response =
        walletService.getLedgerEntry(
            playerId, externalReferenceId, type, gameId, principal.allowedGameIds());

    return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(response);
  }

  private static final java.util.regex.Pattern EXTERNAL_REFERENCE_PATTERN =
      java.util.regex.Pattern.compile("^[A-Za-z0-9._:/-]{1,128}$");
  private static final java.util.regex.Pattern GAME_ID_PATTERN =
      java.util.regex.Pattern.compile("^[a-z0-9][a-z0-9-]{0,63}$");

  private static final BigDecimal MIN_GAME_AMOUNT = new BigDecimal("0.01");
  private static final BigDecimal MAX_REFUND_AMOUNT = new BigDecimal("99999999999999999.99");

  private static void validateIdempotencyKey(@Nullable String idempotencyKey) {
    if (idempotencyKey == null) {
      throw new CasinoException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_ERROR",
          "Validation Failed",
          "A required request header is missing.");
    }
    if (!java.util.regex.Pattern.compile("^[\\x21-\\x7E]{8,128}$")
        .matcher(idempotencyKey)
        .matches()) {
      throw new CasinoException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_ERROR",
          "Validation Failed",
          "Header 'Idempotency-Key' must match ^[\\x21-\\x7E]{8,128}$.");
    }
  }

  private static void validateMutationRequest(InternalWalletMutationRequest request) {
    if (request == null
        || request.amount() == null
        || request.externalReferenceId() == null
        || request.gameId() == null
        || !EXTERNAL_REFERENCE_PATTERN.matcher(request.externalReferenceId()).matches()
        || !GAME_ID_PATTERN.matcher(request.gameId()).matches()) {
      throw new CasinoException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_ERROR",
          "Validation Failed",
          "Request validation failed.");
    }
  }

  private static void validateRefundRequest(InternalRefundRequest request) {
    if (request == null
        || request.amount() == null
        || request.externalReferenceId() == null
        || request.gameId() == null
        || request.reason() == null
        || !EXTERNAL_REFERENCE_PATTERN.matcher(request.externalReferenceId()).matches()
        || !GAME_ID_PATTERN.matcher(request.gameId()).matches()) {
      throw new CasinoException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_ERROR",
          "Validation Failed",
          "Request validation failed.");
    }
  }

  private static void validateAmountBounds(@Nullable BigDecimal amount, BigDecimal maxAmount) {
    if (amount == null
        || amount.scale() > 2
        || amount.compareTo(MIN_GAME_AMOUNT) < 0
        || amount.compareTo(maxAmount) > 0) {
      throw new CasinoException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_ERROR",
          "Validation Failed",
          "Amount is outside the allowed bounds or scale.");
    }
  }

  private static void enforceServiceCap(BigDecimal amount, @Nullable BigDecimal serviceMax) {
    if (serviceMax != null && amount.compareTo(serviceMax) > 0) {
      throw new CasinoException(
          HttpStatus.BAD_REQUEST,
          "VALIDATION_ERROR",
          "Validation Failed",
          "Amount exceeds the maximum allowed for the authenticated game service.");
    }
  }

  private static AuthenticatedService requireServicePrincipal(
      @Nullable Authentication authentication) {
    if (authentication == null
        || !(authentication.getPrincipal() instanceof AuthenticatedService principal)) {
      throw new CasinoException(
          HttpStatus.UNAUTHORIZED,
          "UNAUTHORIZED",
          "Unauthorized",
          "Missing, invalid, or expired internal service authentication credentials.");
    }
    return principal;
  }

  private static void requireAllowedGame(AuthenticatedService principal, String gameId) {
    if (!principal.isGameAllowed(gameId)) {
      throw new CasinoException(
          HttpStatus.FORBIDDEN,
          "GAME_ACCESS_DENIED",
          "Game Access Denied",
          "Authenticated game service is not authorized to access the requested gameId.");
    }
  }

  private static void requireMatch(String value, java.util.regex.Pattern pattern, String detail) {
    if (value == null || !pattern.matcher(value).matches()) {
      throw new CasinoException(
          HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Validation Failed", detail);
    }
  }
}
