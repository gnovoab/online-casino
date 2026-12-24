package com.gnovoab.virtualsports.football.sportsbook.feed.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetStateMachine;
import com.gnovoab.virtualsports.football.sportsbook.bet.persistence.BetsRepository;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedRecordContext;
import com.gnovoab.virtualsports.football.sportsbook.feed.FixtureEvent;
import com.gnovoab.virtualsports.football.sportsbook.feed.OddsEvent;
import com.gnovoab.virtualsports.football.sportsbook.feed.ResultEvent;
import com.gnovoab.virtualsports.football.sportsbook.feed.SequenceGapException;
import com.gnovoab.virtualsports.football.sportsbook.feed.validation.FeedEventParser;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineBufferRepository;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineMetrics;
import com.gnovoab.virtualsports.football.sportsbook.quarantine.QuarantineService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MarketSelectionsRepository;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchesRepository;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultValue;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultsRepository;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementQueuePort;
import com.gnovoab.virtualsports.football.sportsbook.shared.OpsAlert;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.function.Supplier;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@DisplayName("Monotonic feed sequence fencing property invariants on PostgreSQL")
class MonotonicSequencePropertyIntegrationTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");
  private static final String TAG = "vs.soccer.match-events.v1";
  private static final SettlementQueuePort NO_OP_QUEUE =
      new SettlementQueuePort() {
        @Override
        public boolean enqueuePayout(
            UUID betId,
            UUID playerId,
            BigDecimal amount,
            WalletCallContext traceContext,
            Instant now) {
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
          return true;
        }
      };

  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  private JdbcClient jdbc;
  private TransactionTemplate transactions;
  private FeedApplyService service;
  private long offset;

  @BeforeEach
  void setUp() {
    Flyway.configure()
        .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
        .cleanDisabled(false)
        .load()
        .clean();
    Flyway.configure()
        .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
        .load()
        .migrate();
    DriverManagerDataSource dataSource =
        new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    jdbc = JdbcClient.create(dataSource);
    transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    MatchReadModelService readModel =
        new MatchReadModelService(
            new MatchesRepository(jdbc),
            new MarketSelectionsRepository(jdbc),
            new SelectionResultsRepository(jdbc));
    QuarantineBufferRepository buffer = new QuarantineBufferRepository(jdbc);
    QuarantineService quarantine =
        new QuarantineService(
            readModel, buffer, new QuarantineMetrics(new SimpleMeterRegistry(), buffer));
    BetStateMachine betStateMachine = new BetStateMachine(new BetsRepository(jdbc), NO_OP_QUEUE);
    service =
        new FeedApplyService(
            readModel,
            new ProcessedFeedMessagesRepository(jdbc),
            quarantine,
            betStateMachine,
            new FeedEventParser(),
            new OpsAlert(new SimpleMeterRegistry()),
            Clock.fixed(NOW, ZoneOffset.UTC),
            JsonMapper.builder().build());
    offset = 1;
  }

  @Test
  @DisplayName(
      "seeded event streams never lower last_applied_sequence and fence stale/equal/gap/duplicate"
          + " events without mutating state")
  void monotonicSequenceInvariantsAcrossSeededEventStreams() {
    for (long seed : List.of(3L, 29L, 71L, 113L)) {
      String seriesId = "vf-mono-" + seed;
      Random random = new Random(seed);
      UUID fixtureMessageId = UUID.randomUUID();
      assertThat(
              inTx(() ->
                  service.applyLive(
                      new FixtureEvent(
                          1,
                          fixtureMessageId,
                          seriesId,
                          1,
                          NOW,
                          "league",
                          "League",
                          "Home",
                          "Away",
                          NOW.plusSeconds(3600)),
                      context(seriesId))))
          .isEqualTo(ApplyOutcome.APPLIED);
      long expectedLast = 1;
      BigDecimal expectedOdds = null;
      String expectedResult = null;
      List<UUID> appliedMessageIds = new ArrayList<>();
      appliedMessageIds.add(fixtureMessageId);
      for (int step = 0; step < 30; step++) {
        int mode = step < 10 ? step % 10 : random.nextInt(10);
        if (mode <= 4) {
          long sequence = expectedLast + 1;
          UUID messageId = UUID.randomUUID();
          boolean useResult = expectedOdds != null && random.nextBoolean();
          if (useResult) {
            SelectionResultValue value =
                SelectionResultValue.values()[random.nextInt(SelectionResultValue.values().length)];
            ResultEvent event =
                new ResultEvent(
                    1,
                    messageId,
                    seriesId,
                    sequence,
                    NOW,
                    List.of(new ResultEvent.SelectionOutcome("1X2", "HOME", value, false)));
            assertThat(inTx(() -> service.applyLive(event, context(seriesId))))
                .isEqualTo(ApplyOutcome.APPLIED);
            if (expectedResult == null) {
              expectedResult = value.name();
            }
          } else {
            BigDecimal odds = oddsFor(sequence, step);
            OddsEvent event = oddsEvent(seriesId, sequence, messageId, odds);
            assertThat(inTx(() -> service.applyLive(event, context(seriesId))))
                .isEqualTo(ApplyOutcome.APPLIED);
            expectedOdds = odds;
          }
          expectedLast = sequence;
          appliedMessageIds.add(messageId);
        } else if (mode == 5 || mode == 6) {
          if (expectedLast <= 1) {
            continue;
          }
          long sequence = 1L + random.nextInt((int) (expectedLast - 1));
          UUID messageId = UUID.randomUUID();
          OddsEvent event = oddsEvent(seriesId, sequence, messageId, oddsFor(sequence, step));
          assertThat(inTx(() -> service.applyLive(event, context(seriesId))))
              .isEqualTo(ApplyOutcome.FENCED);
        } else if (mode == 7) {
          UUID messageId = UUID.randomUUID();
          OddsEvent event =
              oddsEvent(seriesId, expectedLast, messageId, oddsFor(expectedLast, step));
          assertThat(inTx(() -> service.applyLive(event, context(seriesId))))
              .isEqualTo(ApplyOutcome.FENCED);
        } else if (mode == 8) {
          long sequence = expectedLast + 2 + random.nextInt(3);
          UUID messageId = UUID.randomUUID();
          OddsEvent event = oddsEvent(seriesId, sequence, messageId, oddsFor(sequence, step));
          assertThatThrownBy(() -> inTx(() -> service.applyLive(event, context(seriesId))))
              .isInstanceOf(SequenceGapException.class);
          assertThat(processedMarkerCount(messageId)).isZero();
        } else {
          UUID duplicateMessageId = appliedMessageIds.get(random.nextInt(appliedMessageIds.size()));
          long sequence = expectedLast + 1;
          OddsEvent event =
              oddsEvent(seriesId, sequence, duplicateMessageId, oddsFor(sequence, step));
          assertThat(inTx(() -> service.applyLive(event, context(seriesId))))
              .isEqualTo(ApplyOutcome.DUPLICATE_NOOP);
        }
        long dbLast = lastAppliedSequence(seriesId);
        assertThat(dbLast).isEqualTo(expectedLast);
        Optional<BigDecimal> dbOdds = selectionOdds(seriesId);
        if (expectedOdds == null) {
          assertThat(dbOdds).isEmpty();
        } else {
          assertThat(dbOdds).isPresent();
          assertThat(dbOdds.orElseThrow()).isEqualByComparingTo(expectedOdds);
        }
        Optional<String> dbResult = selectionResult(seriesId);
        if (expectedResult == null) {
          assertThat(dbResult).isEmpty();
        } else {
          assertThat(dbResult).contains(expectedResult);
        }
      }
      assertThat(lastAppliedSequence(seriesId)).isGreaterThan(1);
    }
  }

  private <T> T inTx(Supplier<T> action) {
    return Objects.requireNonNull(transactions.execute(status -> action.get()));
  }

  private FeedRecordContext context(String seriesId) {
    return new FeedRecordContext(
        TAG, 0, offset++, seriesId, "{}".getBytes(StandardCharsets.UTF_8), "{}", null, null, null);
  }

  private static BigDecimal oddsFor(long sequence, int step) {
    int cents = 10 + Math.floorMod((int) (sequence * 17 + step * 11), 89);
    return new BigDecimal("3." + String.format(Locale.ROOT, "%02d", cents));
  }

  private static OddsEvent oddsEvent(
      String seriesId, long sequence, UUID messageId, BigDecimal odds) {
    return new OddsEvent(
        1,
        messageId,
        seriesId,
        sequence,
        NOW,
        NOW.plusSeconds(60),
        sequence,
        List.of(
            new OddsEvent.MarketSnapshot(
                "1X2",
                "Match Result",
                SelectionStatus.OPEN,
                List.of(new OddsEvent.SelectionSnapshot("HOME", SelectionStatus.OPEN, odds)))));
  }

  private long lastAppliedSequence(String seriesId) {
    Long value =
        jdbc.sql("SELECT last_applied_sequence FROM matches WHERE series_id = :seriesId")
            .param("seriesId", seriesId)
            .query(Long.class)
            .single();
    return Objects.requireNonNull(value);
  }

  private Optional<BigDecimal> selectionOdds(String seriesId) {
    return jdbc.sql(
            "SELECT odds_value FROM market_selections WHERE series_id = :seriesId"
                + " AND market_id = '1X2' AND selection_code = 'HOME'")
        .param("seriesId", seriesId)
        .query(BigDecimal.class)
        .optional();
  }

  private Optional<String> selectionResult(String seriesId) {
    return jdbc.sql(
            "SELECT r.result FROM selection_results r JOIN market_selections s"
                + " ON s.id = r.selection_id WHERE s.series_id = :seriesId"
                + " AND s.market_id = '1X2' AND s.selection_code = 'HOME'")
        .param("seriesId", seriesId)
        .query(String.class)
        .optional();
  }

  private int processedMarkerCount(UUID messageId) {
    Integer value =
        jdbc.sql("SELECT count(*) FROM processed_feed_messages WHERE message_id = :messageId")
            .param("messageId", messageId)
            .query(Integer.class)
            .single();
    return Objects.requireNonNull(value);
  }
}
