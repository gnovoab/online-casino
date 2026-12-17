package com.gnovoab.virtualsports.football.sportsbook.settlement;

import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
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

/** Explicit SQL persistence for the durable settlement_outbox with fencing leases. */
@Repository
public class SettlementOutboxRepository {

  static final String COLUMNS =
      "id, bet_id, player_id, operation, refund_reason, amount, idempotency_key, status,"
          + " attempt_count, next_attempt_at, locked_until, lease_owner, lease_token,"
          + " last_error_code, trace_parent, trace_state, correlation_id, created_at,"
          + " completed_at";

  private final JdbcClient jdbc;

  public SettlementOutboxRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public boolean insertIfAbsent(SettlementOutboxRow row) {
    int inserted =
        jdbc.sql(
                "INSERT INTO settlement_outbox (id, bet_id, player_id, operation,"
                    + " refund_reason, amount, idempotency_key, status, attempt_count,"
                    + " next_attempt_at, locked_until, lease_owner, lease_token,"
                    + " last_error_code, trace_parent, trace_state, correlation_id,"
                    + " created_at, completed_at) VALUES (:id, :betId, :playerId, :operation,"
                    + " :refundReason, :amount, :idempotencyKey, :status, :attemptCount,"
                    + " :nextAttemptAt, :lockedUntil, :leaseOwner, :leaseToken,"
                    + " :lastErrorCode, :traceParent, :traceState, :correlationId, :createdAt,"
                    + " :completedAt) ON CONFLICT (bet_id) DO NOTHING")
            .param("id", row.id())
            .param("betId", row.betId())
            .param("playerId", row.playerId())
            .param("operation", row.operation().name())
            .param("refundReason", row.refundReason() == null ? null : row.refundReason().name())
            .param("amount", row.amount())
            .param("idempotencyKey", row.idempotencyKey())
            .param("status", row.status().name())
            .param("attemptCount", row.attemptCount())
            .param("nextAttemptAt", Timestamp.from(row.nextAttemptAt()))
            .param("lockedUntil", timestamp(row.lockedUntil()))
            .param("leaseOwner", row.leaseOwner())
            .param("leaseToken", row.leaseToken())
            .param("lastErrorCode", row.lastErrorCode())
            .param("traceParent", row.traceParent())
            .param("traceState", row.traceState())
            .param("correlationId", row.correlationId())
            .param("createdAt", Timestamp.from(row.createdAt()))
            .param("completedAt", timestamp(row.completedAt()))
            .update();
    return inserted == 1;
  }

  public Optional<SettlementOutboxRow> findById(UUID id) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM settlement_outbox WHERE id = :id")
        .param("id", id)
        .query(SettlementOutboxRepository::map)
        .optional();
  }

  public Optional<SettlementOutboxRow> findByBetId(UUID betId) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM settlement_outbox WHERE bet_id = :betId")
        .param("betId", betId)
        .query(SettlementOutboxRepository::map)
        .optional();
  }

  public Optional<SettlementOutboxRow> lockForUpdateById(UUID id) {
    return jdbc.sql("SELECT " + COLUMNS + " FROM settlement_outbox WHERE id = :id FOR UPDATE")
        .param("id", id)
        .query(SettlementOutboxRepository::map)
        .optional();
  }

  /**
   * Claims due rows (PENDING or expired IN_FLIGHT leases) with FOR UPDATE SKIP LOCKED and sets a
   * fresh lease token. Must be called inside a short claim transaction that commits before HTTP.
   */
  public List<SettlementOutboxRow> claimDue(
      Instant now, Instant lockedUntil, String leaseOwner, int batchSize) {
    List<UUID> ids =
        jdbc.sql(
                "SELECT id FROM settlement_outbox WHERE status IN ('PENDING', 'IN_FLIGHT')"
                    + " AND next_attempt_at <= :now AND (locked_until IS NULL"
                    + " OR locked_until <= :now) ORDER BY next_attempt_at ASC, id ASC"
                    + " LIMIT :batchSize FOR UPDATE SKIP LOCKED")
            .param("now", Timestamp.from(now))
            .param("batchSize", batchSize)
            .query(UUID.class)
            .list();
    return ids.stream()
        .map(id -> {
          UUID token = UUID.randomUUID();
          return jdbc.sql(
                  "UPDATE settlement_outbox SET status = 'IN_FLIGHT',"
                      + " lease_owner = :owner, lease_token = :token,"
                      + " locked_until = :lockedUntil WHERE id = :id RETURNING "
                      + COLUMNS)
              .param("owner", leaseOwner)
              .param("token", token)
              .param("lockedUntil", Timestamp.from(lockedUntil))
              .param("id", id)
              .query(SettlementOutboxRepository::map)
              .single();
        })
        .toList();
  }

  public boolean completeDone(UUID id, UUID leaseToken, Instant now) {
    return jdbc.sql(
                "UPDATE settlement_outbox SET status = 'DONE', completed_at = :now,"
                    + " locked_until = NULL, lease_owner = NULL, lease_token = NULL"
                    + " WHERE id = :id AND status = 'IN_FLIGHT' AND lease_token = :token")
            .param("now", Timestamp.from(now))
            .param("id", id)
            .param("token", leaseToken)
            .update()
        == 1;
  }

  public boolean markRetry(
      UUID id,
      UUID leaseToken,
      Instant now,
      Instant nextAttemptAt,
      @Nullable String lastErrorCode) {
    return jdbc.sql(
                "UPDATE settlement_outbox SET status = 'PENDING',"
                    + " attempt_count = attempt_count + 1, next_attempt_at = :nextAt,"
                    + " last_error_code = :errorCode, locked_until = NULL,"
                    + " lease_owner = NULL, lease_token = NULL WHERE id = :id"
                    + " AND status = 'IN_FLIGHT' AND lease_token = :token")
            .param("nextAt", Timestamp.from(nextAttemptAt))
            .param("errorCode", lastErrorCode)
            .param("id", id)
            .param("token", leaseToken)
            .update()
        == 1;
  }

  public boolean markReconciliationRequired(
      UUID id, UUID leaseToken, @Nullable String lastErrorCode) {
    return jdbc.sql(
                "UPDATE settlement_outbox SET status = 'RECONCILIATION_REQUIRED',"
                    + " last_error_code = :errorCode, locked_until = NULL,"
                    + " lease_owner = NULL, lease_token = NULL WHERE id = :id"
                    + " AND status = 'IN_FLIGHT' AND lease_token = :token")
            .param("errorCode", lastErrorCode)
            .param("id", id)
            .param("token", leaseToken)
            .update()
        == 1;
  }

  static @Nullable Timestamp timestamp(@Nullable Instant value) {
    return value == null ? null : Timestamp.from(value);
  }

  static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp value = rs.getTimestamp(column);
    return value == null ? null : value.toInstant();
  }

  static SettlementOutboxRow map(ResultSet rs, int rowNum) throws SQLException {
    String refundReason = rs.getString("refund_reason");
    return new SettlementOutboxRow(
        rs.getObject("id", UUID.class),
        rs.getObject("bet_id", UUID.class),
        rs.getObject("player_id", UUID.class),
        OutboxOperation.valueOf(rs.getString("operation")),
        refundReason == null ? null : RefundReason.valueOf(refundReason),
        rs.getBigDecimal("amount"),
        rs.getString("idempotency_key"),
        OutboxStatus.valueOf(rs.getString("status")),
        rs.getInt("attempt_count"),
        rs.getTimestamp("next_attempt_at").toInstant(),
        instant(rs, "locked_until"),
        rs.getString("lease_owner"),
        rs.getObject("lease_token", UUID.class),
        rs.getString("last_error_code"),
        rs.getString("trace_parent"),
        rs.getString("trace_state"),
        rs.getString("correlation_id"),
        rs.getTimestamp("created_at").toInstant(),
        instant(rs, "completed_at"));
  }
}
