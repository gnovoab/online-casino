package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetStateMachine;
import com.gnovoab.virtualsports.football.sportsbook.bet.persistence.BetsRepository;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MarketSelectionsRepository;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchesRepository;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultValue;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultsRepository;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import com.gnovoab.virtualsports.football.sportsbook.settlement.SettlementQueuePort;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.RefundReason;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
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

@Testcontainers
@DisplayName("Read-model bootstrap monotonic snapshot fencing")
class BootstrapMonotonicityIntegrationTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");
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
  private SimpleMeterRegistry registry;
  private ReadModelBootstrap bootstrap;
  private StubSnapshotPort port;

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
    TransactionTemplate transactions =
        new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    MatchReadModelService readModel =
        new MatchReadModelService(
            new MatchesRepository(jdbc),
            new MarketSelectionsRepository(jdbc),
            new SelectionResultsRepository(jdbc));
    BetStateMachine betStateMachine = new BetStateMachine(new BetsRepository(jdbc), NO_OP_QUEUE);
    SnapshotApplyService applyService =
        new TransactionalSnapshotApplyService(readModel, betStateMachine, transactions);
    port = new StubSnapshotPort();
    registry = new SimpleMeterRegistry();
    bootstrap =
        new ReadModelBootstrap(
            port,
            applyService,
            new SnapshotRecoveryMetrics(registry),
            Clock.fixed(NOW, ZoneOffset.UTC),
            delay -> {});
  }

  @Test
  @DisplayName(
      "seeded bootstrap sequences never lower last_applied_sequence and ignore stale/equal"
          + " snapshots across repeated applications")
  void bootstrapAppliesSequencesMonotonicallyAcrossSeededRuns() {
    long totalApplied = 0;
    for (long seed : List.of(7L, 19L, 42L, 101L)) {
      String seriesId = "vf-boot-" + seed;
      Random random = new Random(seed);
      long expectedMax = 0;
      BigDecimal expectedOdds = BigDecimal.ONE;
      boolean expectedResult = false;
      for (int step = 0; step < 18; step++) {
        long sequence;
        if (expectedMax == 0) {
          sequence = 1L + random.nextInt(3);
        } else {
          int mode = random.nextInt(10);
          if (mode < 5) {
            sequence = expectedMax + 1 + random.nextInt(3);
          } else if (mode < 8 && expectedMax > 1) {
            sequence = 1L + random.nextInt((int) (expectedMax - 1));
          } else {
            sequence = expectedMax;
          }
        }
        BigDecimal odds = oddsFor(sequence, step);
        boolean withResult = random.nextInt(4) == 0;
        boolean shouldApply = sequence > expectedMax;
        port.setActive(List.of(snapshot(seriesId, sequence, odds, withResult)));
        int applied = bootstrap.bootstrapOnce();
        if (shouldApply) {
          expectedMax = sequence;
          expectedOdds = odds;
          if (withResult) {
            expectedResult = true;
          }
          totalApplied++;
        }
        assertThat(applied).isEqualTo(shouldApply ? 1 : 0);
        assertThat(matchesSequence(seriesId)).isEqualTo(expectedMax);
        assertThat(selectionOdds(seriesId)).isEqualByComparingTo(expectedOdds);
        assertThat(hasResult(seriesId)).isEqualTo(expectedResult);
      }
    }
    assertThat(registry.get("vs.feed.snapshot.applied").counter().count())
        .isEqualTo((double) totalApplied);
  }

  @Test
  @DisplayName(
      "bootstrap batch applies only advancing snapshots in list order and is idempotent on rerun")
  void bootstrapBatchAppliesOnlyAdvancingSnapshotsAndRerunIsIdempotent() {
    port.setActive(
        List.of(
            snapshot("vf-batch-a", 2, new BigDecimal("2.10"), false),
            snapshot("vf-batch-b", 1, new BigDecimal("1.80"), false),
            snapshot("vf-batch-a", 1, new BigDecimal("9.99"), false),
            snapshot("vf-batch-a", 4, new BigDecimal("2.40"), true),
            snapshot("vf-batch-a", 4, new BigDecimal("9.99"), false),
            snapshot("vf-batch-a", 3, new BigDecimal("9.99"), false),
            snapshot("vf-batch-b", 1, new BigDecimal("9.99"), false)));

    assertThat(bootstrap.bootstrapOnce()).isEqualTo(3);
    assertThat(matchesSequence("vf-batch-a")).isEqualTo(4);
    assertThat(selectionOdds("vf-batch-a")).isEqualByComparingTo("2.40");
    assertThat(hasResult("vf-batch-a")).isTrue();
    assertThat(resultCount("vf-batch-a")).isEqualTo(1);
    assertThat(matchesSequence("vf-batch-b")).isEqualTo(1);
    assertThat(selectionOdds("vf-batch-b")).isEqualByComparingTo("1.80");
    assertThat(registry.get("vs.feed.snapshot.applied").counter().count()).isEqualTo(3.0);

    assertThat(bootstrap.bootstrapOnce()).isZero();
    assertThat(matchesSequence("vf-batch-a")).isEqualTo(4);
    assertThat(selectionOdds("vf-batch-a")).isEqualByComparingTo("2.40");
    assertThat(resultCount("vf-batch-a")).isEqualTo(1);
    assertThat(matchesSequence("vf-batch-b")).isEqualTo(1);
    assertThat(registry.get("vs.feed.snapshot.applied").counter().count()).isEqualTo(3.0);
  }

  private long matchesSequence(String seriesId) {
    Long value =
        jdbc.sql("SELECT last_applied_sequence FROM matches WHERE series_id = :seriesId")
            .param("seriesId", seriesId)
            .query(Long.class)
            .single();
    return Objects.requireNonNull(value);
  }

  private BigDecimal selectionOdds(String seriesId) {
    BigDecimal value =
        jdbc.sql(
                "SELECT odds_value FROM market_selections WHERE series_id = :seriesId"
                    + " AND market_id = '1X2' AND selection_code = 'HOME'")
            .param("seriesId", seriesId)
            .query(BigDecimal.class)
            .single();
    return Objects.requireNonNull(value);
  }

  private boolean hasResult(String seriesId) {
    return resultCount(seriesId) > 0;
  }

  private int resultCount(String seriesId) {
    Integer value =
        jdbc.sql(
                "SELECT count(*) FROM selection_results r JOIN market_selections s"
                    + " ON s.id = r.selection_id WHERE s.series_id = :seriesId"
                    + " AND s.selection_code = 'HOME'")
            .param("seriesId", seriesId)
            .query(Integer.class)
            .single();
    return Objects.requireNonNull(value);
  }

  private static BigDecimal oddsFor(long sequence, int step) {
    int cents = 10 + Math.floorMod((int) (sequence * 13 + step * 7), 89);
    return new BigDecimal("2." + String.format(Locale.ROOT, "%02d", cents));
  }

  private static MatchSnapshot snapshot(
      String seriesId, long sequence, BigDecimal odds, boolean withResult) {
    MatchSnapshot.ResultSnapshot result =
        withResult ? new MatchSnapshot.ResultSnapshot(SelectionResultValue.WON, false) : null;
    return new MatchSnapshot(
        seriesId,
        "league",
        "League",
        "Home",
        "Away",
        NOW.plusSeconds(3600),
        sequence,
        List.of(
            new MatchSnapshot.MarketSnapshot(
                "1X2",
                "Match Result",
                SelectionStatus.OPEN,
                List.of(
                    new MatchSnapshot.SelectionSnapshot(
                        "HOME", SelectionStatus.OPEN, odds, 1, NOW.plusSeconds(300), result)))));
  }

  private static final class StubSnapshotPort implements SnapshotRecoveryPort {
    private List<MatchSnapshot> active = new ArrayList<>();

    void setActive(List<MatchSnapshot> snapshots) {
      active = List.copyOf(snapshots);
    }

    @Override
    public List<MatchSnapshot> fetchActiveMatches() {
      return active;
    }

    @Override
    public Optional<MatchSnapshot> fetchSnapshot(String seriesId) {
      return active.stream().filter(snapshot -> snapshot.seriesId().equals(seriesId)).findFirst();
    }
  }

  private static final class TransactionalSnapshotApplyService extends SnapshotApplyService {
    private final TransactionTemplate transactions;

    TransactionalSnapshotApplyService(
        MatchReadModelService readModel,
        BetStateMachine betStateMachine,
        TransactionTemplate transactions) {
      super(readModel, betStateMachine);
      this.transactions = transactions;
    }

    @Override
    public SnapshotApplyResult applySnapshot(MatchSnapshot snapshot, Instant now) {
      return Objects.requireNonNull(
          transactions.execute(status -> super.applySnapshot(snapshot, now)));
    }
  }
}
