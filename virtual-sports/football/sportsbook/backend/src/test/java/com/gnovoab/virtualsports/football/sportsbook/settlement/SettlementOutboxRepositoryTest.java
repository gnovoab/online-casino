package com.gnovoab.virtualsports.football.sportsbook.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.simple.JdbcClient.MappedQuerySpec;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;

@DisplayName("SettlementOutboxRepository SQL mapping and lease updates")
@SuppressWarnings({"NullAway", "unchecked"})
class SettlementOutboxRepositoryTest {

  private static final UUID ID = UUID.fromString("0193c9e0-7c4b-7a10-9f11-2a3b4c5d6e7f");
  private static final UUID BET = UUID.fromString("0193c9e1-7c4b-7a10-9f11-2a3b4c5d6e7f");
  private static final UUID PLAYER = UUID.fromString("0193c9e2-7c4b-7a10-9f11-2a3b4c5d6e7f");

  private static SettlementOutboxRow row() {
    return new SettlementOutboxRow(
        ID,
        BET,
        PLAYER,
        OutboxOperation.REFUND,
        RefundReason.VOID,
        new BigDecimal("2.50"),
        "refund:bet",
        OutboxStatus.PENDING,
        0,
        Instant.EPOCH,
        null,
        null,
        null,
        null,
        "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
        null,
        "corr-1",
        Instant.EPOCH,
        null);
  }

  @Test
  @DisplayName("insertIfAbsent and update methods report affected rows")
  void insertAndUpdates() {
    StatementSpec statement = mock(StatementSpec.class);
    when(statement.param(anyString(), any())).thenReturn(statement);
    JdbcClient jdbc = mock(JdbcClient.class);
    when(jdbc.sql(anyString())).thenReturn(statement);
    SettlementOutboxRepository repo = new SettlementOutboxRepository(jdbc);

    when(statement.update()).thenReturn(1, 0);
    assertThat(repo.insertIfAbsent(row())).isTrue();
    assertThat(repo.insertIfAbsent(row())).isFalse();

    when(statement.update()).thenReturn(1, 0, 1, 0, 1, 0, 1, 0);
    assertThat(repo.completeDone(ID, UUID.randomUUID(), Instant.EPOCH)).isTrue();
    assertThat(repo.completeDone(ID, UUID.randomUUID(), Instant.EPOCH)).isFalse();
    assertThat(repo.markRetry(ID, UUID.randomUUID(), Instant.EPOCH, Instant.EPOCH, null)).isTrue();
    assertThat(repo.markRetry(ID, UUID.randomUUID(), Instant.EPOCH, Instant.EPOCH, "E")).isFalse();
    assertThat(repo.markReconciliationRequired(ID, UUID.randomUUID(), null)).isTrue();
    assertThat(repo.markReconciliationRequired(ID, UUID.randomUUID(), "E")).isFalse();
  }

  @Test
  @DisplayName("claimDue maps claimed rows and lookup queries return mapped rows")
  void claimAndLookups() {
    StatementSpec statement = mock(StatementSpec.class);
    when(statement.param(anyString(), any())).thenReturn(statement);
    ArgumentCaptor<RowMapper<SettlementOutboxRow>> captor =
        (ArgumentCaptor<RowMapper<SettlementOutboxRow>>)
            (ArgumentCaptor<?>) ArgumentCaptor.forClass(RowMapper.class);
    MappedQuerySpec<SettlementOutboxRow> rowSpec = mock(MappedQuerySpec.class);
    when(statement.query(captor.capture())).thenReturn(rowSpec);
    MappedQuerySpec<UUID> idSpec = mock(MappedQuerySpec.class);
    when(statement.query(UUID.class)).thenReturn(idSpec);
    when(idSpec.list()).thenReturn(List.of(ID));
    SettlementOutboxRow claimed = row();
    when(rowSpec.single()).thenReturn(claimed);
    when(rowSpec.optional()).thenReturn(Optional.of(claimed));
    JdbcClient jdbc = mock(JdbcClient.class);
    when(jdbc.sql(anyString())).thenReturn(statement);
    SettlementOutboxRepository repo = new SettlementOutboxRepository(jdbc);

    assertThat(repo.claimDue(Instant.EPOCH, Instant.EPOCH, "owner", 10)).containsExactly(claimed);
    assertThat(repo.findById(ID)).contains(claimed);
    assertThat(repo.findByBetId(BET)).contains(claimed);
    assertThat(repo.lockForUpdateById(ID)).contains(claimed);

    assertThat(SettlementOutboxRepository.timestamp(null)).isNull();
    assertThat(SettlementOutboxRepository.timestamp(Instant.EPOCH))
        .isEqualTo(Timestamp.from(Instant.EPOCH));
  }

  @Test
  @DisplayName("mapper handles null nullable timestamps and rejection reason")
  void mapperNullableColumns() throws Exception {
    ResultSet rs = mock(ResultSet.class);
    when(rs.getObject("id", UUID.class)).thenReturn(ID);
    when(rs.getObject("bet_id", UUID.class)).thenReturn(BET);
    when(rs.getObject("player_id", UUID.class)).thenReturn(PLAYER);
    when(rs.getString("operation")).thenReturn("PAYOUT");
    when(rs.getString("refund_reason")).thenReturn(null);
    when(rs.getBigDecimal("amount")).thenReturn(new BigDecimal("5.00"));
    when(rs.getString("idempotency_key")).thenReturn("payout:bet");
    when(rs.getString("status")).thenReturn("PENDING");
    when(rs.getInt("attempt_count")).thenReturn(0);
    when(rs.getTimestamp("next_attempt_at")).thenReturn(Timestamp.from(Instant.EPOCH));
    when(rs.getTimestamp("locked_until")).thenReturn(null);
    when(rs.getString("lease_owner")).thenReturn(null);
    when(rs.getObject("lease_token", UUID.class)).thenReturn(null);
    when(rs.getString("last_error_code")).thenReturn(null);
    when(rs.getString("trace_parent")).thenReturn(null);
    when(rs.getString("trace_state")).thenReturn(null);
    when(rs.getString("correlation_id")).thenReturn(null);
    when(rs.getTimestamp("created_at")).thenReturn(Timestamp.from(Instant.EPOCH));
    when(rs.getTimestamp("completed_at")).thenReturn(null);

    SettlementOutboxRow mapped = SettlementOutboxRepository.map(rs, 0);
    assertThat(mapped.operation()).isEqualTo(OutboxOperation.PAYOUT);
    assertThat(mapped.refundReason()).isNull();
    assertThat(mapped.lockedUntil()).isNull();
    assertThat(mapped.completedAt()).isNull();
    assertThat(SettlementOutboxRepository.instant(rs, "completed_at")).isNull();
  }
}
