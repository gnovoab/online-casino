package com.gnovoab.virtualsports.football.sportsbook.bet.persistence;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetRow;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Explicit SQL persistence for bets with guarded status/lease transitions. */
@Repository
public class BetsRepository {

  static final String COLUMNS =
      "id, player_id, series_id, selection_id, market_id, selection_code, stake,"
          + " accepted_odds, odds_version, expected_odds, client_idempotency_key, request_hash,"
          + " status, failure_code, failure_http_status, wager_transaction_id,"
          + " wager_balance_after, payout_amount, finalize_deadline, placement_lease_owner,"
          + " placement_lease_token, placement_lease_expires_at, reconcile_next_at,"
          + " reconcile_attempts, reconcile_lease_owner, reconcile_lease_token,"
          + " reconcile_locked_until, created_at, updated_at";

  private final JdbcClient jdbc;

  public BetsRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public void insert(BetRow row) {
    jdbc.sql(
            "INSERT INTO bets (id, player_id, series_id, selection_id, market_id,"
                + " selection_code, stake, accepted_odds, odds_version, expected_odds,"
                + " client_idempotency_key, request_hash, status, failure_code,"
                + " failure_http_status, wager_transaction_id, wager_balance_after,"
                + " payout_amount, finalize_deadline, placement_lease_owner,"
                + " placement_lease_token, placement_lease_expires_at, reconcile_next_at,"
                + " reconcile_attempts, reconcile_lease_owner, reconcile_lease_token,"
                + " reconcile_locked_until, created_at, updated_at) VALUES (:id, :playerId,"
                + " :seriesId, :selectionId, :marketId, :selectionCode, :stake, :acceptedOdds,"
                + " :oddsVersion, :expectedOdds, :clientIdempotencyKey, :requestHash, :status,"
                + " :failureCode, :failureHttpStatus, :wagerTransactionId,"
                + " :wagerBalanceAfter, :payoutAmount, :finalizeDeadline, :placementLeaseOwner,"
                + " :placementLeaseToken, :placementLeaseExpiresAt, :reconcileNextAt,"
                + " :reconcileAttempts, :reconcileLeaseOwner, :reconcileLeaseToken,"
                + " :reconcileLockedUntil, :createdAt, :updatedAt)")
        .param("id", row.id())
        .param("playerId", row.playerId())
        .param("seriesId", row.seriesId())
        .param("selectionId", row.selectionId())
        .param("marketId", row.marketId())
        .param("selectionCode", row.selectionCode())
        .param("stake", row.stake())
        .param("acceptedOdds", row.acceptedOdds())
        .param("oddsVersion", row.oddsVersion())
        .param("expectedOdds", row.expectedOdds())
        .param("clientIdempotencyKey", row.clientIdempotencyKey())
        .param("requestHash", row.requestHash())
        .param("status", row.status().name())
        .param("failureCode", row.failureCode())
        .param("failureHttpStatus", row.failureHttpStatus())
        .param("wagerTransactionId", row.wagerTransactionId())
        .param("wagerBalanceAfter", row.wagerBalanceAfter())
        .param("payoutAmount", row.payoutAmount())
        .param("finalizeDeadline", Timestamp.from(row.finalizeDeadline()))
        .param("placementLeaseOwner", row.placementLeaseOwner())
        .param("placementLeaseToken", row.placementLeaseToken())
        .param("placementLeaseExpiresAt", timestamp(row.placementLeaseExpiresAt()))
        .param("reconcileNextAt", timestamp(row.reconcileNextAt()))
        .param("reconcileAttempts", row.reconcileAttempts())
        .param("reconcileLeaseOwner", row.reconcileLeaseOwner())
        .param("reconcileLeaseToken", row.reconcileLeaseToken())
        .param("reconcileLockedUntil", timestamp(row.reconcileLockedUntil()))
        .param("createdAt", Timestamp.from(row.createdAt()))
        .param("updatedAt", Timestamp.from(row.updatedAt()))
        .update();
  }

  public Optional<BetRow> findByPlayerIdAndClientKey(UUID playerId, String clientKey) {
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM bets WHERE player_id = :playerId"
                + " AND client_idempotency_key = :clientKey")
        .param("playerId", playerId)
        .param("clientKey", clientKey)
        .query(BetsRepository::map)
        .optional();
  }

  public Optional<BetRow> findById(UUID id) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM bets WHERE id = :id")
        .param("id", id)
        .query(BetsRepository::map)
        .optional();
  }

  public Optional<BetRow> findByIdAndPlayerId(UUID id, UUID playerId) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM bets WHERE id = :id AND player_id = :playerId")
        .param("id", id)
        .param("playerId", playerId)
        .query(BetsRepository::map)
        .optional();
  }

  public Optional<BetRow> lockForUpdate(UUID id) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM bets WHERE id = :id FOR UPDATE")
        .param("id", id)
        .query(BetsRepository::map)
        .optional();
  }

  public List<BetRow> lockOpenForSelectionOrdered(UUID selectionId) {
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM bets WHERE selection_id = :selectionId AND status = 'OPEN'"
                + " ORDER BY id ASC FOR UPDATE")
        .param("selectionId", selectionId)
        .query(BetsRepository::map)
        .list();
  }

  public List<BetRow> findPageByPlayer(
      UUID playerId, @Nullable BetStatus status, int limit, long offset) {
    if (status == null) {
      return jdbc.sql(
              "SELECT "
                  + COLUMNS
                  + " FROM bets WHERE player_id = :playerId ORDER BY created_at DESC, id DESC"
                  + " LIMIT :limit OFFSET :offset")
          .param("playerId", playerId)
          .param("limit", limit)
          .param("offset", offset)
          .query(BetsRepository::map)
          .list();
    }
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM bets WHERE player_id = :playerId AND status = :status"
                + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset")
        .param("playerId", playerId)
        .param("status", status.name())
        .param("limit", limit)
        .param("offset", offset)
        .query(BetsRepository::map)
        .list();
  }

  public long countByPlayer(UUID playerId, @Nullable BetStatus status) {
    Long count;
    if (status == null) {
      count =
          jdbc.sql("SELECT count(*) FROM bets WHERE player_id = :playerId")
              .param("playerId", playerId)
              .query(Long.class)
              .single();
    } else {
      count =
          jdbc.sql("SELECT count(*) FROM bets WHERE player_id = :playerId AND status = :status")
              .param("playerId", playerId)
              .param("status", status.name())
              .query(Long.class)
              .single();
    }
    return count == null ? 0L : count;
  }

  public boolean markOpenFromPending(
      UUID id,
      UUID placementToken,
      @Nullable UUID wagerTransactionId,
      @Nullable BigDecimal wagerBalanceAfter,
      Instant now) {
    return update(
        "UPDATE bets SET status = 'OPEN', wager_transaction_id = :wagerTransactionId,"
            + " wager_balance_after = :wagerBalanceAfter, placement_lease_owner = NULL,"
            + " placement_lease_token = NULL, placement_lease_expires_at = NULL,"
            + " updated_at = :now WHERE id = :id AND status = 'PENDING_WAGER'"
            + " AND placement_lease_token = :token",
        id,
        placementToken,
        now,
        Params.of("wagerTransactionId", wagerTransactionId)
            .and("wagerBalanceAfter", wagerBalanceAfter));
  }

  public boolean markRejectedRefundPendingFromPending(UUID id, UUID placementToken, Instant now) {
    return update(
        "UPDATE bets SET status = 'REJECTED_REFUND_PENDING', placement_lease_owner = NULL,"
            + " placement_lease_token = NULL, placement_lease_expires_at = NULL,"
            + " updated_at = :now WHERE id = :id AND status = 'PENDING_WAGER'"
            + " AND placement_lease_token = :token",
        id,
        placementToken,
        now,
        Params.empty());
  }

  public boolean markRejectedRefundPendingFromFailed(UUID id, Instant now) {
    return update(
        "UPDATE bets SET status = 'REJECTED_REFUND_PENDING', placement_lease_owner = NULL,"
            + " placement_lease_token = NULL, placement_lease_expires_at = NULL,"
            + " updated_at = :now WHERE id = :id AND status = 'FAILED'",
        id,
        null,
        now,
        Params.empty());
  }

  public boolean markFailedFromPending(
      UUID id,
      UUID placementToken,
      String failureCode,
      @Nullable Integer failureHttpStatus,
      Instant now) {
    return update(
        "UPDATE bets SET status = 'FAILED', failure_code = :failureCode,"
            + " failure_http_status = :failureHttpStatus, placement_lease_owner = NULL,"
            + " placement_lease_token = NULL, placement_lease_expires_at = NULL,"
            + " updated_at = :now WHERE id = :id AND status = 'PENDING_WAGER'"
            + " AND placement_lease_token = :token",
        id,
        placementToken,
        now,
        Params.of("failureCode", failureCode).and("failureHttpStatus", failureHttpStatus));
  }

  public boolean markFailedFromReconcile(
      UUID id, UUID reconcileToken, String failureCode, Instant now) {
    return update(
        "UPDATE bets SET status = 'FAILED', failure_code = :failureCode,"
            + " failure_http_status = NULL, placement_lease_owner = NULL,"
            + " placement_lease_token = NULL, placement_lease_expires_at = NULL,"
            + " reconcile_lease_owner = NULL, reconcile_lease_token = NULL,"
            + " reconcile_locked_until = NULL, reconcile_next_at = NULL,"
            + " updated_at = :now WHERE id = :id AND status IN ('PENDING_WAGER', 'WAGER_UNKNOWN')"
            + " AND reconcile_lease_token = :token",
        id,
        reconcileToken,
        now,
        Params.of("failureCode", failureCode));
  }

  public boolean markWagerUnknownFromPending(
      UUID id, UUID placementToken, Instant now, Instant reconcileNextAt) {
    return update(
        "UPDATE bets SET status = 'WAGER_UNKNOWN', reconcile_next_at = :nextAt,"
            + " reconcile_attempts = 0, placement_lease_owner = NULL,"
            + " placement_lease_token = NULL, placement_lease_expires_at = NULL,"
            + " reconcile_lease_owner = NULL, reconcile_lease_token = NULL,"
            + " reconcile_locked_until = NULL, updated_at = :now WHERE id = :id"
            + " AND status = 'PENDING_WAGER' AND placement_lease_token = :token",
        id,
        placementToken,
        now,
        Params.of("nextAt", Timestamp.from(reconcileNextAt)));
  }

  public boolean markSettledFromOpen(
      UUID id, BetStatus target, @Nullable BigDecimal payoutAmount, Instant now) {
    return update(
        "UPDATE bets SET status = :target, payout_amount = :payoutAmount, updated_at = :now"
            + " WHERE id = :id AND status = 'OPEN'",
        id,
        null,
        now,
        Params.of("target", target.name()).and("payoutAmount", payoutAmount));
  }

  public boolean markSettledWon(UUID id, Instant now) {
    return update(
        "UPDATE bets SET status = 'SETTLED_WON', reconcile_lease_owner = NULL,"
            + " reconcile_lease_token = NULL, reconcile_locked_until = NULL,"
            + " updated_at = :now WHERE id = :id AND status = 'SETTLED_WIN_PAYOUT_PENDING'",
        id,
        null,
        now,
        Params.empty());
  }

  public boolean markSettledVoid(UUID id, Instant now) {
    return update(
        "UPDATE bets SET status = 'SETTLED_VOID', reconcile_lease_owner = NULL,"
            + " reconcile_lease_token = NULL, reconcile_locked_until = NULL,"
            + " updated_at = :now WHERE id = :id AND status = 'SETTLED_VOID_REFUND_PENDING'",
        id,
        null,
        now,
        Params.empty());
  }

  public boolean markRejectedRefunded(UUID id, Instant now) {
    return update(
        "UPDATE bets SET status = 'REJECTED_REFUNDED', reconcile_lease_owner = NULL,"
            + " reconcile_lease_token = NULL, reconcile_locked_until = NULL,"
            + " updated_at = :now WHERE id = :id AND status = 'REJECTED_REFUND_PENDING'",
        id,
        null,
        now,
        Params.empty());
  }

  public boolean markOpenFromReconcile(
      UUID id,
      UUID reconcileToken,
      @Nullable UUID wagerTransactionId,
      @Nullable BigDecimal wagerBalanceAfter,
      Instant now) {
    return update(
        "UPDATE bets SET status = 'OPEN', wager_transaction_id = :wagerTransactionId,"
            + " wager_balance_after = :wagerBalanceAfter, placement_lease_owner = NULL,"
            + " placement_lease_token = NULL, placement_lease_expires_at = NULL,"
            + " reconcile_lease_owner = NULL, reconcile_lease_token = NULL,"
            + " reconcile_locked_until = NULL, reconcile_next_at = NULL, updated_at = :now"
            + " WHERE id = :id AND status IN ('PENDING_WAGER', 'WAGER_UNKNOWN')"
            + " AND reconcile_lease_token = :token",
        id,
        reconcileToken,
        now,
        Params.of("wagerTransactionId", wagerTransactionId)
            .and("wagerBalanceAfter", wagerBalanceAfter));
  }

  public boolean markRejectedRefundPendingFromReconcile(UUID id, UUID reconcileToken, Instant now) {
    return update(
        "UPDATE bets SET status = 'REJECTED_REFUND_PENDING', placement_lease_owner = NULL,"
            + " placement_lease_token = NULL, placement_lease_expires_at = NULL,"
            + " reconcile_lease_owner = NULL, reconcile_lease_token = NULL,"
            + " reconcile_locked_until = NULL, reconcile_next_at = NULL, updated_at = :now"
            + " WHERE id = :id AND status IN ('PENDING_WAGER', 'WAGER_UNKNOWN')"
            + " AND reconcile_lease_token = :token",
        id,
        reconcileToken,
        now,
        Params.empty());
  }

  public boolean rescheduleReconcile(
      UUID id, UUID reconcileToken, Instant now, Instant nextAttemptAt, int attempts) {
    return update(
        "UPDATE bets SET status = 'WAGER_UNKNOWN', reconcile_next_at = :nextAt,"
            + " reconcile_attempts = :attempts, placement_lease_owner = NULL,"
            + " placement_lease_token = NULL, placement_lease_expires_at = NULL,"
            + " reconcile_lease_owner = NULL, reconcile_lease_token = NULL,"
            + " reconcile_locked_until = NULL, updated_at = :now"
            + " WHERE id = :id AND status IN ('PENDING_WAGER', 'WAGER_UNKNOWN')"
            + " AND reconcile_lease_token = :token",
        id,
        reconcileToken,
        now,
        Params.of("nextAt", Timestamp.from(nextAttemptAt)).and("attempts", attempts));
  }

  public boolean markReconciliationRequiredFromReconcile(
      UUID id, UUID reconcileToken, Instant now) {
    return update(
        "UPDATE bets SET status = 'RECONCILIATION_REQUIRED', placement_lease_owner = NULL,"
            + " placement_lease_token = NULL, placement_lease_expires_at = NULL,"
            + " reconcile_lease_owner = NULL, reconcile_lease_token = NULL,"
            + " reconcile_locked_until = NULL, updated_at = :now WHERE id = :id"
            + " AND status IN ('PENDING_WAGER', 'WAGER_UNKNOWN')"
            + " AND reconcile_lease_token = :token",
        id,
        reconcileToken,
        now,
        Params.empty());
  }

  public boolean markReconciliationRequired(UUID id, Instant now) {
    return update(
        "UPDATE bets SET status = 'RECONCILIATION_REQUIRED', placement_lease_owner = NULL,"
            + " placement_lease_token = NULL, placement_lease_expires_at = NULL,"
            + " reconcile_lease_owner = NULL, reconcile_lease_token = NULL,"
            + " reconcile_locked_until = NULL, updated_at = :now WHERE id = :id"
            + " AND status IN ('PENDING_WAGER', 'WAGER_UNKNOWN', 'OPEN',"
            + " 'REJECTED_REFUND_PENDING', 'SETTLED_WIN_PAYOUT_PENDING',"
            + " 'SETTLED_VOID_REFUND_PENDING')",
        id,
        null,
        now,
        Params.empty());
  }

  public List<BetRow> claimReconcileCandidates(
      Instant now, String leaseOwner, Instant lockedUntil, int batchSize) {
    List<UUID> ids =
        jdbc.sql(
                "SELECT id FROM bets WHERE ((status = 'WAGER_UNKNOWN'"
                    + " AND reconcile_next_at IS NOT NULL AND reconcile_next_at <= :now)"
                    + " OR (status = 'PENDING_WAGER' AND (placement_lease_expires_at IS NULL"
                    + " OR placement_lease_expires_at <= :now)))"
                    + " AND (reconcile_locked_until IS NULL OR reconcile_locked_until <= :now)"
                    + " ORDER BY created_at ASC, id ASC LIMIT :batchSize FOR UPDATE SKIP LOCKED")
            .param("now", Timestamp.from(now))
            .param("batchSize", batchSize)
            .query(UUID.class)
            .list();
    return ids.stream()
        .map(id -> {
          UUID token = UUID.randomUUID();
          return jdbc.sql(
                  "UPDATE bets SET reconcile_lease_owner = :owner,"
                      + " reconcile_lease_token = :token,"
                      + " reconcile_locked_until = :lockedUntil WHERE id = :id RETURNING "
                      + COLUMNS)
              .param("owner", leaseOwner)
              .param("token", token)
              .param("lockedUntil", Timestamp.from(lockedUntil))
              .param("id", id)
              .query(BetsRepository::map)
              .single();
        })
        .toList();
  }

  private boolean update(String sql, UUID id, @Nullable UUID token, Instant now, Params params) {
    JdbcClient.StatementSpec spec = jdbc.sql(sql).param("id", id).param("now", Timestamp.from(now));
    if (token != null) {
      spec = spec.param("token", token);
    }
    for (var entry : params.entries().entrySet()) {
      spec = spec.param(entry.getKey(), entry.getValue());
    }
    return spec.update() == 1;
  }

  static @Nullable Timestamp timestamp(@Nullable Instant value) {
    return value == null ? null : Timestamp.from(value);
  }

  static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp value = rs.getTimestamp(column);
    return value == null ? null : value.toInstant();
  }

  static BetRow map(ResultSet rs, int rowNum) throws SQLException {
    return new BetRow(
        rs.getObject("id", UUID.class),
        rs.getObject("player_id", UUID.class),
        rs.getString("series_id"),
        rs.getObject("selection_id", UUID.class),
        rs.getString("market_id"),
        rs.getString("selection_code"),
        rs.getBigDecimal("stake"),
        rs.getBigDecimal("accepted_odds"),
        rs.getLong("odds_version"),
        rs.getBigDecimal("expected_odds"),
        rs.getString("client_idempotency_key"),
        rs.getString("request_hash"),
        BetStatus.valueOf(rs.getString("status")),
        rs.getString("failure_code"),
        rs.getObject("failure_http_status", Integer.class),
        rs.getObject("wager_transaction_id", UUID.class),
        rs.getBigDecimal("wager_balance_after"),
        rs.getBigDecimal("payout_amount"),
        rs.getTimestamp("finalize_deadline").toInstant(),
        rs.getString("placement_lease_owner"),
        rs.getObject("placement_lease_token", UUID.class),
        instant(rs, "placement_lease_expires_at"),
        instant(rs, "reconcile_next_at"),
        rs.getInt("reconcile_attempts"),
        rs.getString("reconcile_lease_owner"),
        rs.getObject("reconcile_lease_token", UUID.class),
        instant(rs, "reconcile_locked_until"),
        rs.getTimestamp("created_at").toInstant(),
        rs.getTimestamp("updated_at").toInstant());
  }

  /** Small parameter map holder avoiding nullable Map.of. */
  record Params(java.util.Map<String, @Nullable Object> entries) {
    static Params empty() {
      return new Params(new java.util.LinkedHashMap<>());
    }

    static Params of(String key, @Nullable Object value) {
      java.util.Map<String, @Nullable Object> map = new java.util.LinkedHashMap<>();
      map.put(key, value);
      return new Params(map);
    }

    Params and(String key, @Nullable Object value) {
      entries.put(key, value);
      return this;
    }
  }
}
