package com.gnovoab.virtualsports.football.engine.infrastructure.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.gnovoab.virtualsports.football.engine.config.KafkaTopicConfig;
import com.gnovoab.virtualsports.football.engine.league.LeagueScheduler;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxPublicationService;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxRelay;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxRelayProperties;
import com.gnovoab.virtualsports.football.engine.outbox.RelayResult;
import com.gnovoab.virtualsports.football.engine.outbox.persistence.OutboxEventRepository;
import com.gnovoab.virtualsports.football.engine.testsupport.MutableClock;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    properties = {
      "spring.flyway.user=test",
      "spring.flyway.password=test",
      "spring.kafka.admin.auto-create=true",
      "football.kafka.topics.auto-create=true",
      "engine.scheduler.enabled=false",
      "engine.relay.enabled=false"
    })
@Import(KafkaOutboxRelayIntegrationTest.ClockOverride.class)
@Testcontainers
@DisplayName(
    "Kafka Outbox Relay — ordered at-least-once publication, headers, leader lock, no skip")
class KafkaOutboxRelayIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Container
  static final KafkaContainer KAFKA =
      new KafkaContainer(DockerImageName.parse("apache/kafka-native:3.8.1"));

  private static final MutableClock CLOCK = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));

  @DynamicPropertySource
  static void kafkaProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class ClockOverride {
    @Bean
    @Primary
    Clock testClock() {
      return CLOCK;
    }
  }

  @Autowired private LeagueScheduler scheduler;
  @Autowired private OutboxRelay outboxRelay;
  @Autowired private OutboxEventRepository outboxEventRepository;
  @Autowired private OutboxPublicationService publicationService;
  @Autowired private OutboxRelayProperties relayProperties;
  @Autowired private DataSource dataSource;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private KafkaTemplate<String, String> kafkaTemplate;

  private final JsonMapper jsonMapper = JsonMapper.builder().build();

  @BeforeEach
  void truncateDatabase() {
    jdbcTemplate.execute(
        "TRUNCATE TABLE outbox_events, selection_results, selections, markets, matches, leagues"
            + " RESTART IDENTITY CASCADE");
  }

  private String createFixtureAndOdds(Instant t0) {
    CLOCK.set(t0);
    scheduler.tick();
    CLOCK.set(t0.plusSeconds(30));
    scheduler.tick();
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT series_id FROM matches ORDER BY scheduled_kickoff LIMIT 1", String.class));
  }

  @Test
  @DisplayName(
      "publishes unpublished rows in id order with seriesId key and W3C/correlation headers")
  void publishesInCommitOrderWithHeaders() {
    String seriesId = createFixtureAndOdds(Instant.parse("2026-12-17T12:00:00Z"));
    List<Map<String, Object>> rowsBefore =
        jdbcTemplate.queryForList(
            "SELECT id, sequence_number, event_type, message_id, payload::text AS payload"
                + " FROM outbox_events WHERE series_id = ? ORDER BY id",
            seriesId);
    assertThat(rowsBefore).hasSize(3);

    RelayResult result = outboxRelay.relayPending();

    assertThat(result).isEqualTo(RelayResult.of(3, 0));
    assertThat(
            Objects.requireNonNull(
                jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM outbox_events WHERE published_at IS NULL AND series_id = ?",
                    Integer.class,
                    seriesId)))
        .isZero();
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT publish_attempts FROM outbox_events WHERE series_id = ? ORDER BY id",
                Integer.class,
                seriesId))
        .containsOnly(1);
    assertThat(outboxRelay.relayPending()).isEqualTo(RelayResult.of(0, 0));

    List<ConsumerRecord<String, String>> records = consumeSeriesRecords(seriesId, 3);
    assertThat(records).hasSize(3);
    assertThat(records).extracting(ConsumerRecord::key).containsOnly(seriesId);
    assertThat(records)
        .extracting(record -> record.headers().lastHeader("traceparent"))
        .allSatisfy(KafkaOutboxRelayIntegrationTest::assertValidTraceHeader);

    List<String> messageIds = new ArrayList<>();
    for (int index = 0; index < records.size(); index++) {
      ConsumerRecord<String, String> record = records.get(index);
      JsonNode payload = jsonMapper.readTree(record.value());
      assertThat(payload.get("sequenceNumber").longValue()).isEqualTo(index + 1L);
      assertThat(payload.get("seriesId").stringValue()).isEqualTo(seriesId);
      assertThat(payload.get("eventType").stringValue())
          .isEqualTo(rowsBefore.get(index).get("event_type"));
      assertThat(payload.get("messageId").stringValue())
          .isEqualTo(String.valueOf(rowsBefore.get(index).get("message_id")));
      assertThat(record.headers().lastHeader("x-correlation-id")).isNotNull();
      assertThat(record.headers().lastHeader("baggage")).isNull();
      messageIds.add(payload.get("messageId").stringValue());
    }
    assertThat(messageIds).doesNotHaveDuplicates();
    assertThat(jsonMapper.readTree(records.get(0).value()).get("eventType").stringValue())
        .isEqualTo("FIXTURE");
    assertThat(jsonMapper.readTree(records.get(1).value()).get("eventType").stringValue())
        .isEqualTo("ODDS");
    assertThat(
            jsonMapper
                .readTree(records.get(1).value())
                .get("markets")
                .get(0)
                .get("selections")
                .get(0)
                .get("odds")
                .isString())
        .isTrue();
  }

  private static void assertValidTraceHeader(Header header) {
    assertThat(header).isNotNull();
    String value =
        new String(Objects.requireNonNull(header).value(), java.nio.charset.StandardCharsets.UTF_8);
    assertThat(value).matches("^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");
  }

  @Test
  @DisplayName("a non-leader relay instance does not publish while another session holds the lock")
  void leaderAdvisoryLockExcludesOtherRelayInstances() throws Exception {
    String seriesId = createFixtureAndOdds(Instant.parse("2026-12-17T15:00:00Z"));
    try (Connection connection = dataSource.getConnection()) {
      assertThat(tryLock(connection, true)).isTrue();
      try {
        RelayResult result = outboxRelay.relayPending();
        assertThat(result).isEqualTo(RelayResult.notLeader());
        assertThat(
                Objects.requireNonNull(
                    jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM outbox_events WHERE published_at IS NULL"
                            + " AND series_id = ?",
                        Integer.class,
                        seriesId)))
            .isEqualTo(3);
      } finally {
        assertThat(tryLock(connection, false)).isTrue();
      }
    }
    assertThat(outboxRelay.relayPending()).isEqualTo(RelayResult.of(3, 0));
  }

  private static boolean tryLock(Connection connection, boolean acquire) throws Exception {
    String sql = acquire ? "SELECT pg_try_advisory_lock(?)" : "SELECT pg_advisory_unlock(?)";
    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setLong(1, KafkaOutboxRelay.LEADER_LOCK_KEY);
      try (ResultSet resultSet = statement.executeQuery()) {
        return resultSet.next() && resultSet.getBoolean(1);
      }
    }
  }

  @Test
  @DisplayName("publish failure increments attempts, stops progress, and skips no rows")
  void publishFailureStopsWithoutSkipping() {
    String seriesId = createFixtureAndOdds(Instant.parse("2026-12-18T12:00:00Z"));
    @SuppressWarnings("unchecked")
    KafkaTemplate<String, String> failingTemplate = mock(KafkaTemplate.class);
    doThrow(new RuntimeException("broker unavailable"))
        .when(failingTemplate)
        .send(any(ProducerRecord.class));
    KafkaOutboxRelay failingRelay =
        new KafkaOutboxRelay(
            dataSource,
            outboxEventRepository,
            publicationService,
            failingTemplate,
            relayProperties,
            Clock.fixed(Instant.parse("2026-12-18T12:00:40Z"), ZoneOffset.UTC));

    RelayResult failed = failingRelay.relayPending();

    assertThat(failed).isEqualTo(RelayResult.of(0, 1));
    List<Map<String, Object>> rows =
        jdbcTemplate.queryForList(
            "SELECT sequence_number, publish_attempts, published_at FROM outbox_events"
                + " WHERE series_id = ? ORDER BY id",
            seriesId);
    assertThat(rows).hasSize(3);
    assertThat(rows.get(0).get("publish_attempts")).isEqualTo(1);
    assertThat(rows.get(0).get("published_at")).isNull();
    assertThat(rows.get(1).get("publish_attempts")).isEqualTo(0);
    assertThat(rows.get(2).get("publish_attempts")).isEqualTo(0);

    assertThat(outboxRelay.relayPending()).isEqualTo(RelayResult.of(3, 0));
    List<Map<String, Object>> after =
        jdbcTemplate.queryForList(
            "SELECT publish_attempts, published_at FROM outbox_events WHERE series_id = ? ORDER BY id",
            seriesId);
    assertThat(after).allSatisfy(row -> assertThat(row.get("published_at")).isNotNull());
    assertThat(after.get(0).get("publish_attempts")).isEqualTo(2);
  }

  @Test
  @DisplayName("restart after an unmarked ack republishes the same messageId (consumer dedup safe)")
  void restartRedeliveryKeepsMessageIdDeterministic() {
    String seriesId = createFixtureAndOdds(Instant.parse("2026-12-18T15:00:00Z"));
    assertThat(outboxRelay.relayPending()).isEqualTo(RelayResult.of(3, 0));
    List<ConsumerRecord<String, String>> firstDelivery = consumeSeriesRecords(seriesId, 3);
    String firstMessageId =
        jsonMapper.readTree(firstDelivery.get(0).value()).get("messageId").stringValue();

    jdbcTemplate.update(
        "UPDATE outbox_events SET published_at = NULL WHERE series_id = ? AND sequence_number = 1",
        seriesId);
    KafkaOutboxRelay restartedRelay =
        new KafkaOutboxRelay(
            dataSource,
            outboxEventRepository,
            publicationService,
            kafkaTemplate,
            relayProperties,
            Clock.fixed(Instant.parse("2026-12-18T15:00:40Z"), ZoneOffset.UTC));
    assertThat(restartedRelay.relayPending()).isEqualTo(RelayResult.of(1, 0));
    assertThat(restartedRelay.relayPending()).isEqualTo(RelayResult.of(0, 0));

    List<ConsumerRecord<String, String>> deliveries = consumeSeriesRecords(seriesId, 4);
    assertThat(deliveries).hasSize(4);
    assertThat(deliveries.get(3).value()).isEqualTo(deliveries.get(0).value());
    assertThat(jsonMapper.readTree(deliveries.get(3).value()).get("messageId").stringValue())
        .isEqualTo(firstMessageId);
    assertThat(
            Objects.requireNonNull(
                jdbcTemplate.queryForObject(
                    "SELECT publish_attempts FROM outbox_events WHERE series_id = ?"
                        + " AND sequence_number = 1",
                    Integer.class,
                    seriesId)))
        .isEqualTo(2);
  }

  private List<ConsumerRecord<String, String>> consumeSeriesRecords(String seriesId, int expected) {
    Map<String, Object> props = new HashMap<>();
    props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
    props.put(ConsumerConfig.GROUP_ID_CONFIG, "outbox-test-" + UUID.randomUUID());
    props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
    props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    List<ConsumerRecord<String, String>> collected = new ArrayList<>();
    long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
      consumer.subscribe(List.of(KafkaTopicConfig.MATCH_EVENTS_TOPIC));
      while (System.nanoTime() < deadline) {
        ConsumerRecords<String, String> batch = consumer.poll(Duration.ofMillis(300));
        for (ConsumerRecord<String, String> record : batch) {
          if (seriesId.equals(record.key())) {
            collected.add(record);
          }
        }
        if (collected.size() >= expected) {
          break;
        }
      }
    }
    return collected;
  }
}
