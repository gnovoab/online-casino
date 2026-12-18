package com.gnovoab.casino.slot.round.persistence;

import com.gnovoab.casino.slot.round.GameRound;
import com.gnovoab.casino.slot.round.RoundStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Exclusive owner of {@code game_rounds} writes and reads. Every state transition is a short
 * DB-only transaction using guarded SQL predicates on expected {@code status} and fencing {@code
 * lease_token} (ADR-SL-02/05/08); no HTTP or wallet call is ever made inside a transaction.
 */
public final class RoundPersistence {

  /** Upper bound for a single TX-A claim arm batch; mirrors {@code slot.sweeper.batch-size}. */
  public static final int MAX_CLAIM_BATCH_SIZE = 100;

  private static final int MAX_CREATION_ATTEMPTS = 5;

  private final GameRoundRepository repository;
  private final TransactionTemplate transactionTemplate;
  private final JdbcTemplate jdbcTemplate;

  public RoundPersistence(
      GameRoundRepository repository,
      PlatformTransactionManager transactionManager,
      JdbcTemplate jdbcTemplate) {
    this.repository = repository;
    this.transactionTemplate = new TransactionTemplate(transactionManager);
    this.jdbcTemplate = jdbcTemplate;
  }

  /**
   * Runs the lookup-before-conflict decision and, for a new key, inserts {@code INITIATED} with its
   * in-flight lease marker in one short transaction. Unique-index violations from concurrent
   * creators roll back and re-run the decision against the now-visible row (same-key vs distinct
   * key told apart by data).
   */
  public RoundCreationDecision createOrLookup(
      UUID playerId,
      String gameId,
      String clientIdempotencyKey,
      String requestHash,
      long coinValueMinorUnits,
      long totalBetMinorUnits,
      Instant now,
      Instant lockedUntil,
      String leaseOwner,
      UUID leaseToken) {
    for (int attempt = 0; attempt < MAX_CREATION_ATTEMPTS; attempt++) {
      try {
        return Objects.requireNonNull(
            transactionTemplate.execute(status ->
                createOrLookupInTransaction(
                    playerId,
                    gameId,
                    clientIdempotencyKey,
                    requestHash,
                    coinValueMinorUnits,
                    totalBetMinorUnits,
                    now,
                    lockedUntil,
                    leaseOwner,
                    leaseToken)),
            "Round creation transaction returned no decision");
      } catch (DataIntegrityViolationException ex) {
        if (!isUniqueKeyRace(ex)) {
          throw ex;
        }
        // Concurrent creator won the idempotency or active-round unique index; re-run the decision.
      }
    }
    Optional<RoundCreationDecision> finalDecision =
        finalLookupAfterRace(playerId, gameId, clientIdempotencyKey);
    if (finalDecision.isPresent()) {
      return finalDecision.get();
    }
    throw new IllegalStateException("Unable to resolve round creation race after retries");
  }

  private Optional<RoundCreationDecision> finalLookupAfterRace(
      UUID playerId, String gameId, String clientIdempotencyKey) {
    Optional<GameRoundEntity> existing =
        repository.findByPlayerIdAndGameIdAndClientIdempotencyKey(
            playerId, gameId, clientIdempotencyKey);
    if (existing.isPresent()) {
      return Optional.of(new RoundCreationDecision.Existing(toDomain(existing.get())));
    }
    List<GameRoundEntity> active =
        repository.findByPlayerIdAndGameIdAndStatusIn(playerId, gameId, RoundStatus.ACTIVE_STATES);
    if (!active.isEmpty()) {
      return Optional.of(RoundCreationDecision.ActiveConflict.INSTANCE);
    }
    return Optional.empty();
  }

  private static boolean isUniqueKeyRace(DataIntegrityViolationException ex) {
    Throwable current = ex;
    while (current != null) {
      if (current instanceof SQLException sql && "23505".equals(sql.getSQLState())) {
        return true;
      }
      if (current instanceof ConstraintViolationException hibernate
          && "23505".equals(hibernate.getSQLState())) {
        return true;
      }
      current = current.getCause();
    }
    return false;
  }

  private RoundCreationDecision createOrLookupInTransaction(
      UUID playerId,
      String gameId,
      String clientIdempotencyKey,
      String requestHash,
      long coinValueMinorUnits,
      long totalBetMinorUnits,
      Instant now,
      Instant lockedUntil,
      String leaseOwner,
      UUID leaseToken) {
    Optional<GameRoundEntity> existing =
        repository.findByPlayerIdAndGameIdAndClientIdempotencyKey(
            playerId, gameId, clientIdempotencyKey);
    if (existing.isPresent()) {
      return new RoundCreationDecision.Existing(toDomain(existing.get()));
    }
    List<GameRoundEntity> active =
        repository.findByPlayerIdAndGameIdAndStatusIn(playerId, gameId, RoundStatus.ACTIVE_STATES);
    if (!active.isEmpty()) {
      Optional<GameRoundEntity> sameKey =
          repository.findByPlayerIdAndGameIdAndClientIdempotencyKey(
              playerId, gameId, clientIdempotencyKey);
      if (sameKey.isPresent()) {
        return new RoundCreationDecision.Existing(toDomain(sameKey.get()));
      }
      return RoundCreationDecision.ActiveConflict.INSTANCE;
    }
    GameRoundEntity entity =
        GameRoundEntity.newInitiated(
            UUID.randomUUID(),
            playerId,
            gameId,
            clientIdempotencyKey,
            requestHash,
            coinValueMinorUnits,
            totalBetMinorUnits,
            now,
            lockedUntil,
            leaseOwner,
            leaseToken);
    GameRoundEntity saved = repository.saveAndFlush(entity);
    return new RoundCreationDecision.Created(toDomain(saved));
  }

  public Optional<GameRound> findById(UUID roundId) {
    return repository.findById(roundId).map(RoundPersistence::toDomain);
  }

  public Optional<GameRound> findByIdAndPlayer(UUID roundId, UUID playerId, String gameId) {
    return repository
        .findByIdAndPlayerIdAndGameId(roundId, playerId, gameId)
        .map(RoundPersistence::toDomain);
  }

  public Optional<GameRound> findLatest(UUID playerId, String gameId) {
    return repository
        .findFirstByPlayerIdAndGameIdOrderByCreatedAtDescIdDesc(playerId, gameId)
        .map(RoundPersistence::toDomain);
  }

  /**
   * Short guarded read part of the pre-send/retry fencing check: true only while this handler's
   * {@code INITIATED} lease token matches and has not expired.
   */
  public boolean isLeaseHeld(UUID roundId, UUID leaseToken, Instant now) {
    Integer count =
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM game_rounds WHERE id = ? AND status = 'INITIATED'"
                + " AND lease_token = ? AND locked_until > ?",
            Integer.class,
            roundId,
            leaseToken,
            Timestamp.from(now));
    return count != null && count > 0;
  }

  /**
   * TX-A of the leased sweeper (ADR-SL-08): in one short transaction, locks bounded due rows with
   * {@code FOR UPDATE SKIP LOCKED} across both arms (due {@code WAGER_UNKNOWN}/{@code
   * PAYOUT_PENDING}; null-safe stale {@code INITIATED}) in deterministic due-time/id order, mints
   * one fresh DB {@code gen_random_uuid()} fencing token per claimed row, and commits the lease
   * before any HTTP call. {@code leaseOwner} is diagnostics only and never a fence.
   */
  public List<ClaimedRound> claimDueRounds(
      Instant now, Duration leaseDuration, String leaseOwner, int batchSize) {
    Objects.requireNonNull(now, "now");
    Objects.requireNonNull(leaseDuration, "leaseDuration");
    Objects.requireNonNull(leaseOwner, "leaseOwner");
    if (leaseDuration.isZero() || leaseDuration.isNegative()) {
      throw new IllegalArgumentException("claim leaseDuration must be positive");
    }
    if (batchSize < 1 || batchSize > MAX_CLAIM_BATCH_SIZE) {
      throw new IllegalArgumentException(
          "claim batchSize must be between 1 and " + MAX_CLAIM_BATCH_SIZE);
    }
    return Objects.requireNonNull(
        transactionTemplate.execute(
            status -> claimDueRoundsInTransaction(now, leaseDuration, leaseOwner, batchSize)),
        "Sweeper claim transaction returned no result");
  }

  private List<ClaimedRound> claimDueRoundsInTransaction(
      Instant now, Duration leaseDuration, String leaseOwner, int batchSize) {
    Timestamp nowTs = Timestamp.from(now);
    List<UUID> dueRows =
        jdbcTemplate.query(
            """
            SELECT id FROM game_rounds
            WHERE status IN ('WAGER_UNKNOWN', 'PAYOUT_PENDING')
              AND (next_retry_at IS NULL OR next_retry_at <= ?)
              AND (locked_until IS NULL OR locked_until <= ?)
            ORDER BY next_retry_at, id
            LIMIT ?
            FOR UPDATE SKIP LOCKED
            """,
            (rs, rowNum) -> rs.getObject("id", UUID.class),
            nowTs,
            nowTs,
            batchSize);
    List<UUID> staleInitiated =
        jdbcTemplate.query(
            """
            SELECT id FROM game_rounds
            WHERE status = 'INITIATED' AND (locked_until IS NULL OR locked_until <= ?)
            ORDER BY locked_until, id
            LIMIT ?
            FOR UPDATE SKIP LOCKED
            """,
            (rs, rowNum) -> rs.getObject("id", UUID.class),
            nowTs,
            batchSize);
    List<UUID> claimedIds = new ArrayList<>(dueRows.size() + staleInitiated.size());
    claimedIds.addAll(dueRows);
    claimedIds.addAll(staleInitiated);
    if (claimedIds.isEmpty()) {
      return List.of();
    }
    Instant lockedUntil = now.plus(leaseDuration);
    StringBuilder placeholders = new StringBuilder();
    List<Object> params = new ArrayList<>();
    params.add(Timestamp.from(lockedUntil));
    params.add(leaseOwner);
    params.add(nowTs);
    for (int i = 0; i < claimedIds.size(); i++) {
      if (i > 0) {
        placeholders.append(", ");
      }
      placeholders.append('?');
      params.add(claimedIds.get(i));
    }
    String updateSql =
        "UPDATE game_rounds"
            + " SET locked_until = ?, lease_owner = ?, lease_token = gen_random_uuid(),"
            + " updated_at = ?"
            + " WHERE id IN ("
            + placeholders
            + ")"
            + " RETURNING id, player_id, game_id, status, coin_value_minor, total_bet_minor,"
            + " total_win_minor, attempt_count, next_retry_at, created_at, lease_owner,"
            + " lease_token";
    List<ClaimedRound> claimedRows =
        jdbcTemplate.query(
            updateSql, (rs, rowNum) -> mapClaimedRound(rs, now, lockedUntil), params.toArray());
    Map<UUID, ClaimedRound> byId = new LinkedHashMap<>();
    for (ClaimedRound claimed : claimedRows) {
      byId.put(claimed.roundId(), claimed);
    }
    List<ClaimedRound> ordered = new ArrayList<>(claimedIds.size());
    for (UUID id : claimedIds) {
      ClaimedRound claimed = byId.get(id);
      if (claimed != null) {
        ordered.add(claimed);
      }
    }
    return List.copyOf(ordered);
  }

  private static ClaimedRound mapClaimedRound(ResultSet rs, Instant claimedAt, Instant lockedUntil)
      throws SQLException {
    UUID leaseToken = Objects.requireNonNull(rs.getObject("lease_token", UUID.class));
    String leaseOwner = Objects.requireNonNull(rs.getString("lease_owner"));
    return new ClaimedRound(
        rs.getObject("id", UUID.class),
        rs.getObject("player_id", UUID.class),
        rs.getString("game_id"),
        RoundStatus.valueOf(rs.getString("status")),
        rs.getLong("coin_value_minor"),
        rs.getLong("total_bet_minor"),
        nullableLong(rs, "total_win_minor"),
        rs.getInt("attempt_count"),
        nullableInstant(rs, "next_retry_at"),
        Objects.requireNonNull(rs.getTimestamp("created_at")).toInstant(),
        claimedAt,
        lockedUntil,
        leaseOwner,
        leaseToken);
  }

  private static @Nullable Long nullableLong(ResultSet rs, String column) throws SQLException {
    long value = rs.getLong(column);
    return rs.wasNull() ? null : value;
  }

  private static @Nullable Instant nullableInstant(ResultSet rs, String column)
      throws SQLException {
    Timestamp timestamp = rs.getTimestamp(column);
    return timestamp == null ? null : timestamp.toInstant();
  }

  /**
   * Single-commit RNG resolution to zero-win {@code SETTLED} from caller-supplied expected status
   * ({@code INITIATED} or {@code WAGER_UNKNOWN}) fenced on status + lease token.
   */
  public int commitWagerConfirmedSettled(
      UUID roundId,
      RoundStatus expectedStatus,
      UUID leaseToken,
      Instant now,
      long balanceAfterWagerMinor,
      long totalWinMinor,
      String stepsJson,
      String mathModelId,
      String mathVersion,
      String mathHash) {
    return jdbcTemplate.update(
        """
        UPDATE game_rounds
        SET status = 'SETTLED',
            balance_after_wager_minor = ?,
            total_win_minor = ?,
            steps = CAST(? AS jsonb),
            math_model_id = ?,
            math_version = ?,
            math_hash = ?,
            balance_after_payout_minor = ?,
            settled_at = ?,
            next_retry_at = NULL,
            locked_until = NULL,
            lease_owner = NULL,
            lease_token = NULL,
            updated_at = ?
        WHERE id = ? AND status = ? AND status IN ('INITIATED', 'WAGER_UNKNOWN')
          AND lease_token = ?
        """,
        balanceAfterWagerMinor,
        totalWinMinor,
        stepsJson,
        mathModelId,
        mathVersion,
        mathHash,
        balanceAfterWagerMinor,
        Timestamp.from(now),
        Timestamp.from(now),
        roundId,
        expectedStatus.name(),
        leaseToken);
  }

  /**
   * Single-commit RNG resolution to winning {@code PAYOUT_PENDING} from caller-supplied expected
   * status ({@code INITIATED} or {@code WAGER_UNKNOWN}) with creator lease + due time.
   */
  public int commitWagerConfirmedPayoutPending(
      UUID roundId,
      RoundStatus expectedStatus,
      UUID leaseToken,
      Instant now,
      long balanceAfterWagerMinor,
      long totalWinMinor,
      String stepsJson,
      String mathModelId,
      String mathVersion,
      String mathHash,
      String leaseOwner,
      Instant lockedUntil,
      Instant nextRetryAt) {
    return jdbcTemplate.update(
        """
        UPDATE game_rounds
        SET status = 'PAYOUT_PENDING',
            balance_after_wager_minor = ?,
            total_win_minor = ?,
            steps = CAST(? AS jsonb),
            math_model_id = ?,
            math_version = ?,
            math_hash = ?,
            balance_after_payout_minor = NULL,
            settled_at = NULL,
            next_retry_at = ?,
            locked_until = ?,
            lease_owner = ?,
            lease_token = ?,
            updated_at = ?
        WHERE id = ? AND status = ? AND status IN ('INITIATED', 'WAGER_UNKNOWN')
          AND lease_token = ?
        """,
        balanceAfterWagerMinor,
        totalWinMinor,
        stepsJson,
        mathModelId,
        mathVersion,
        mathHash,
        Timestamp.from(nextRetryAt),
        Timestamp.from(lockedUntil),
        leaseOwner,
        leaseToken,
        Timestamp.from(now),
        roundId,
        expectedStatus.name(),
        leaseToken);
  }

  public int markWagerUnknown(
      UUID roundId, RoundStatus expectedStatus, UUID leaseToken, Instant now, Instant nextRetryAt) {
    return jdbcTemplate.update(
        """
        UPDATE game_rounds
        SET status = 'WAGER_UNKNOWN',
            next_retry_at = ?,
            locked_until = NULL,
            lease_owner = NULL,
            lease_token = NULL,
            attempt_count = attempt_count + 1,
            updated_at = ?
        WHERE id = ? AND status = ? AND status IN ('INITIATED', 'WAGER_UNKNOWN')
          AND lease_token = ?
        """,
        Timestamp.from(nextRetryAt),
        Timestamp.from(now),
        roundId,
        expectedStatus.name(),
        leaseToken);
  }

  public int markFailed(
      UUID roundId,
      RoundStatus expectedStatus,
      UUID leaseToken,
      Instant now,
      String failureCode,
      int failureHttpStatus) {
    return jdbcTemplate.update(
        """
        UPDATE game_rounds
        SET status = 'FAILED',
            failure_code = ?,
            failure_http_status = ?,
            next_retry_at = NULL,
            locked_until = NULL,
            lease_owner = NULL,
            lease_token = NULL,
            attempt_count = attempt_count + 1,
            updated_at = ?
        WHERE id = ? AND status = ? AND status IN ('INITIATED', 'WAGER_UNKNOWN')
          AND lease_token = ?
        """,
        failureCode,
        failureHttpStatus,
        Timestamp.from(now),
        roundId,
        expectedStatus.name(),
        leaseToken);
  }

  public int settlePayout(
      UUID roundId,
      RoundStatus expectedStatus,
      UUID leaseToken,
      Instant now,
      long balanceAfterPayoutMinor) {
    return jdbcTemplate.update(
        """
        UPDATE game_rounds
        SET status = 'SETTLED',
            balance_after_payout_minor = ?,
            settled_at = ?,
            next_retry_at = NULL,
            locked_until = NULL,
            lease_owner = NULL,
            lease_token = NULL,
            attempt_count = attempt_count + 1,
            updated_at = ?
        WHERE id = ? AND status = ? AND status IN ('PAYOUT_PENDING')
          AND lease_token = ?
        """,
        balanceAfterPayoutMinor,
        Timestamp.from(now),
        Timestamp.from(now),
        roundId,
        expectedStatus.name(),
        leaseToken);
  }

  public int releasePayoutTransient(
      UUID roundId, RoundStatus expectedStatus, UUID leaseToken, Instant now, Instant nextRetryAt) {
    return jdbcTemplate.update(
        """
        UPDATE game_rounds
        SET next_retry_at = ?,
            locked_until = NULL,
            lease_owner = NULL,
            lease_token = NULL,
            attempt_count = attempt_count + 1,
            updated_at = ?
        WHERE id = ? AND status = ? AND status IN ('PAYOUT_PENDING')
          AND lease_token = ?
        """,
        Timestamp.from(nextRetryAt),
        Timestamp.from(now),
        roundId,
        expectedStatus.name(),
        leaseToken);
  }

  public int markReconciliationRequired(
      UUID roundId, RoundStatus expectedStatus, UUID leaseToken, Instant now) {
    return jdbcTemplate.update(
        """
        UPDATE game_rounds
        SET status = 'RECONCILIATION_REQUIRED',
            next_retry_at = NULL,
            locked_until = NULL,
            lease_owner = NULL,
            lease_token = NULL,
            attempt_count = attempt_count + 1,
            updated_at = ?
        WHERE id = ? AND status = ? AND status IN ('INITIATED', 'WAGER_UNKNOWN', 'PAYOUT_PENDING')
          AND lease_token = ?
        """,
        Timestamp.from(now),
        roundId,
        expectedStatus.name(),
        leaseToken);
  }

  private static GameRound toDomain(GameRoundEntity entity) {
    return new GameRound(
        entity.getId(),
        entity.getPlayerId(),
        entity.getGameId(),
        entity.getClientIdempotencyKey(),
        entity.getRequestHash(),
        entity.getStatus(),
        entity.getCoinValueMinor(),
        entity.getTotalBetMinor(),
        entity.getTotalWinMinor(),
        entity.getMathModelId(),
        entity.getMathVersion(),
        entity.getMathHash(),
        entity.getSteps(),
        entity.getBalanceAfterWagerMinor(),
        entity.getBalanceAfterPayoutMinor(),
        entity.getFailureCode(),
        entity.getFailureHttpStatus(),
        entity.getAttemptCount(),
        entity.getNextRetryAt(),
        entity.getLockedUntil(),
        entity.getLeaseOwner(),
        entity.getLeaseToken(),
        entity.getCreatedAt(),
        entity.getUpdatedAt(),
        entity.getSettledAt());
  }
}
