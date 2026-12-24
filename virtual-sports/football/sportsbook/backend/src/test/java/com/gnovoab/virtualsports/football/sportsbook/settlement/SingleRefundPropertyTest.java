package com.gnovoab.virtualsports.football.sportsbook.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetRow;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStateMachine;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;
import com.gnovoab.virtualsports.football.sportsbook.bet.persistence.BetsRepository;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultValue;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

// NullAway: Mockito stubs, captured nullable BetRow fields and explicit nullable records are
// asserted directly in this property test.
@SuppressWarnings("NullAway")
@DisplayName("Single-refund and single-money-movement property invariants")
class SingleRefundPropertyTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");
  private static final String TRACEPARENT =
      "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

  @Test
  @DisplayName(
      "SettlementService keeps the first payout/refund row per bet and never enqueues a second")
  void settlementOutboxKeepsFirstWinsRowPerBet() {
    for (long seed : List.of(11L, 23L, 37L, 53L)) {
      SettlementOutboxRepository outbox = mock(SettlementOutboxRepository.class);
      Map<UUID, SettlementOutboxRow> rows = new LinkedHashMap<>();
      when(outbox.insertIfAbsent(any()))
          .thenAnswer(invocation -> {
            SettlementOutboxRow row = invocation.getArgument(0);
            return rows.putIfAbsent(row.betId(), row) == null;
          });
      SettlementService service = new SettlementService(outbox);
      Random random = new Random(seed);
      List<UUID> betIds = new ArrayList<>();
      for (int i = 0; i < 4; i++) {
        betIds.add(UUID.randomUUID());
      }
      Map<UUID, ExpectedFirst> expected = new LinkedHashMap<>();
      for (int i = 0; i < betIds.size(); i++) {
        UUID betId = betIds.get(i);
        UUID playerId = UUID.randomUUID();
        boolean payout = i % 2 == 0;
        BigDecimal amount = BigDecimal.valueOf(100 + random.nextInt(900), 2);
        RefundReason reason = i % 4 == 1 ? RefundReason.VOID : RefundReason.REJECTED_WAGER;
        WalletCallContext context = new WalletCallContext("corr-first-" + i, TRACEPARENT, null);
        boolean accepted =
            payout
                ? service.enqueuePayout(betId, playerId, amount, context, NOW)
                : service.enqueueRefund(betId, playerId, amount, reason, context, NOW);
        assertThat(accepted).isTrue();
        expected.put(
            betId, new ExpectedFirst(payout, playerId, amount, payout ? null : reason, context));
        assertThat(rows).hasSize(i + 1);
      }
      for (int step = 0; step < 60; step++) {
        UUID betId = betIds.get(random.nextInt(betIds.size()));
        boolean payout = random.nextBoolean();
        BigDecimal amount = BigDecimal.valueOf(100 + random.nextInt(900), 2);
        RefundReason reason =
            random.nextBoolean() ? RefundReason.VOID : RefundReason.REJECTED_WAGER;
        WalletCallContext context = new WalletCallContext("corr-repeat-" + step, TRACEPARENT, null);
        boolean accepted =
            payout
                ? service.enqueuePayout(betId, UUID.randomUUID(), amount, context, NOW)
                : service.enqueueRefund(betId, UUID.randomUUID(), amount, reason, context, NOW);
        assertThat(accepted).isFalse();
        assertThat(rows).hasSize(betIds.size());
      }
      for (UUID betId : betIds) {
        SettlementOutboxRow row = rows.get(betId);
        ExpectedFirst first = expected.get(betId);
        assertThat(row).isNotNull();
        assertThat(row.betId()).isEqualTo(betId);
        assertThat(row.playerId()).isEqualTo(first.playerId());
        assertThat(row.amount()).isEqualByComparingTo(first.amount());
        assertThat(row.status()).isEqualTo(OutboxStatus.PENDING);
        assertThat(row.attemptCount()).isZero();
        assertThat(row.nextAttemptAt()).isEqualTo(NOW);
        assertThat(row.createdAt()).isEqualTo(NOW);
        assertThat(row.traceParent()).isEqualTo(TRACEPARENT);
        assertThat(row.correlationId()).isEqualTo(first.context().correlationId());
        if (first.payout()) {
          assertThat(row.operation()).isEqualTo(OutboxOperation.PAYOUT);
          assertThat(row.refundReason()).isNull();
          assertThat(row.idempotencyKey()).isEqualTo("payout:" + betId);
        } else {
          assertThat(row.operation()).isEqualTo(OutboxOperation.REFUND);
          assertThat(row.refundReason()).isEqualTo(first.reason());
          assertThat(row.idempotencyKey()).isEqualTo("refund:" + betId);
        }
      }
    }
  }

  @Test
  @DisplayName(
      "BetStateMachine settlement moves money at most once per bet across random result replays")
  void betSettlementMovesMoneyAtMostOncePerBetAcrossRandomResultReplays() {
    for (long seed : List.of(5L, 17L, 31L, 47L, 61L)) {
      Random random = new Random(seed);
      Map<UUID, BetStatus> statuses = new HashMap<>();
      Map<UUID, BetRow> rows = new LinkedHashMap<>();
      List<UUID> selectionIds = new ArrayList<>();
      for (int s = 0; s < 3; s++) {
        UUID selectionId = UUID.randomUUID();
        selectionIds.add(selectionId);
        for (int b = 0; b < 2; b++) {
          UUID betId = UUID.randomUUID();
          BigDecimal stake = BigDecimal.valueOf(100 + random.nextInt(900), 2);
          BigDecimal odds = BigDecimal.valueOf(110 + random.nextInt(300), 2);
          rows.put(betId, openBet(betId, selectionId, stake, odds));
          statuses.put(betId, BetStatus.OPEN);
        }
      }
      BetsRepository bets = mock(BetsRepository.class);
      when(bets.lockOpenForSelectionOrdered(any()))
          .thenAnswer(invocation -> {
            UUID selectionId = invocation.getArgument(0);
            return rows.values().stream()
                .filter(row ->
                    row.selectionId().equals(selectionId)
                        && statuses.get(row.id()) == BetStatus.OPEN)
                .sorted(Comparator.comparing(BetRow::id))
                .toList();
          });
      when(bets.markSettledFromOpen(any(), any(), any(), any()))
          .thenAnswer(invocation -> {
            UUID betId = invocation.getArgument(0);
            BetStatus target = invocation.getArgument(1);
            if (statuses.get(betId) == BetStatus.OPEN) {
              statuses.put(betId, target);
              return true;
            }
            return false;
          });
      List<Movement> movements = new ArrayList<>();
      SettlementQueuePort queue =
          new SettlementQueuePort() {
            @Override
            public boolean enqueuePayout(
                UUID betId,
                UUID playerId,
                BigDecimal amount,
                WalletCallContext traceContext,
                Instant now) {
              movements.add(new Movement(OutboxOperation.PAYOUT, betId, amount, null));
              return true;
            }

            @Override
            public boolean enqueueRefund(
                UUID betId,
                UUID playerId,
                BigDecimal amount,
                RefundReason reason,
                WalletCallContext traceContext,
                Instant now) {
              movements.add(new Movement(OutboxOperation.REFUND, betId, amount, reason));
              return true;
            }
          };
      BetStateMachine machine = new BetStateMachine(bets, queue);
      Map<UUID, Integer> movementCount = new HashMap<>();
      for (int step = 0; step < 20; step++) {
        UUID selectionId = selectionIds.get(random.nextInt(selectionIds.size()));
        SelectionResultValue result =
            SelectionResultValue.values()[random.nextInt(SelectionResultValue.values().length)];
        List<Movement> expectedMovements = new ArrayList<>();
        Map<UUID, BetStatus> expectedStatuses = new HashMap<>();
        for (BetRow row : rows.values()) {
          if (row.selectionId().equals(selectionId) && statuses.get(row.id()) == BetStatus.OPEN) {
            switch (result) {
              case WON -> {
                BigDecimal payout =
                    row.stake().multiply(row.acceptedOdds()).setScale(2, RoundingMode.HALF_UP);
                expectedMovements.add(new Movement(OutboxOperation.PAYOUT, row.id(), payout, null));
                expectedStatuses.put(row.id(), BetStatus.SETTLED_WIN_PAYOUT_PENDING);
              }
              case LOST -> expectedStatuses.put(row.id(), BetStatus.SETTLED_LOST);
              case VOID -> {
                expectedMovements.add(
                    new Movement(OutboxOperation.REFUND, row.id(), row.stake(), RefundReason.VOID));
                expectedStatuses.put(row.id(), BetStatus.SETTLED_VOID_REFUND_PENDING);
              }
              default -> throw new IllegalStateException("Unsupported result " + result);
            }
          }
        }
        int before = movements.size();
        machine.settleOpenBetsForSelection(selectionId, result, NOW, WalletCallContext.empty());
        assertThat(statuses).containsAllEntriesOf(expectedStatuses);
        assertThat(movements.subList(before, movements.size()))
            .containsExactlyInAnyOrderElementsOf(expectedMovements);
        for (Movement movement : expectedMovements) {
          movementCount.merge(movement.betId(), 1, Integer::sum);
        }
      }
      assertThat(movementCount.values()).allMatch(count -> count == 1);
      assertThat(movements).extracting(Movement::betId).doesNotHaveDuplicates();
      for (Movement movement : movements) {
        if (movement.operation() == OutboxOperation.PAYOUT) {
          assertThat(movement.reason()).isNull();
        } else {
          assertThat(movement.operation()).isEqualTo(OutboxOperation.REFUND);
          assertThat(movement.reason()).isEqualTo(RefundReason.VOID);
        }
      }
    }
  }

  private static BetRow openBet(
      UUID betId, UUID selectionId, BigDecimal stake, BigDecimal acceptedOdds) {
    return new BetRow(
        betId,
        UUID.randomUUID(),
        "vf-1",
        selectionId,
        "1X2",
        "HOME",
        stake,
        acceptedOdds,
        1,
        acceptedOdds,
        "key-" + betId,
        "hash",
        BetStatus.OPEN,
        null,
        null,
        null,
        null,
        null,
        NOW.plusSeconds(30),
        null,
        null,
        null,
        null,
        0,
        null,
        null,
        null,
        NOW,
        NOW);
  }

  private record ExpectedFirst(
      boolean payout,
      UUID playerId,
      BigDecimal amount,
      @Nullable RefundReason reason,
      WalletCallContext context) {}

  private record Movement(
      OutboxOperation operation, UUID betId, BigDecimal amount, @Nullable RefundReason reason) {}
}
