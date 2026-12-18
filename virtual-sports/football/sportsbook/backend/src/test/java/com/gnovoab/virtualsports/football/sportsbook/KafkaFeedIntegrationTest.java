package com.gnovoab.virtualsports.football.sportsbook;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.sportsbook.quarantine.dlq.DlqAlertRelay;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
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
      "football.workers.enabled=true",
      "football.workers.scheduling-enabled=false",
      "football.feed.consumer-auto-startup=true",
      "spring.kafka.admin.auto-create=true",
      "football.kafka.topics.auto-create=true"
    })
@Testcontainers
@SuppressWarnings("NullAway")
class KafkaFeedIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String MATCH_TOPIC = "vs.soccer.match-events.v1";
  private static final String DLQ_TOPIC = "vs.soccer.sportsbook.dlq.v1";
  private static final String TRACEPARENT =
      "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Container
  static final KafkaContainer KAFKA =
      new KafkaContainer(DockerImageName.parse("apache/kafka-native:3.8.1"));

  @DynamicPropertySource
  static void kafkaProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
  }

  @Autowired private JdbcTemplate jdbc;
  @Autowired private DlqAlertRelay dlqRelay;

  private Map<String, Object> common(String eventType, String seriesId, long seq) {
    Map<String, Object> map = new LinkedHashMap<>();
    map.put("schemaVersion", 1);
    map.put("messageId", UUID.randomUUID().toString());
    map.put("seriesId", seriesId);
    map.put("sequenceNumber", seq);
    map.put("eventType", eventType);
    map.put("occurredAt", Instant.now().toString());
    return map;
  }

  private Map<String, Object> fixture(String seriesId) {
    Map<String, Object> fixture = common("FIXTURE", seriesId, 1);
    fixture.put("competitionId", "virtual-league-s1");
    fixture.put("competitionName", "Virtual Soccer League");
    fixture.put("homeTeam", "Home FC");
    fixture.put("awayTeam", "Away FC");
    fixture.put("kickoffAt", Instant.now().plusSeconds(3600).toString());
    return fixture;
  }

  private Map<String, Object> odds(String seriesId, long seq, String oddsValue) {
    Map<String, Object> odds = common("ODDS", seriesId, seq);
    odds.put("snapshotType", "PRE_MATCH");
    odds.put("validUntil", Instant.now().plusSeconds(300).toString());
    odds.put("oddsVersion", seq - 1);
    Map<String, Object> info = new LinkedHashMap<>();
    info.put("sc", "pre-match");
    info.put("co", "virtual-league-s1");
    info.put("pl", "round-1");
    info.put("plsc", "seed-smoke");
    odds.put("info", info);
    Map<String, Object> selection = new LinkedHashMap<>();
    selection.put("selectionCode", "HOME");
    selection.put("status", "OPEN");
    selection.put("odds", oddsValue);
    Map<String, Object> market = new LinkedHashMap<>();
    market.put("marketId", "1X2");
    market.put("name", "Match Result (1X2)");
    market.put("status", "OPEN");
    market.put("selections", List.of(selection));
    odds.put("markets", List.of(market));
    return odds;
  }

  private void produce(String key, String value) throws Exception {
    Properties props = new Properties();
    props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
    props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
    props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
    props.put(ProducerConfig.ACKS_CONFIG, "all");
    try (KafkaProducer<String, String> producer = new KafkaProducer<>(props)) {
      ProducerRecord<String, String> record = new ProducerRecord<>(MATCH_TOPIC, key, value);
      record.headers().add("traceparent", TRACEPARENT.getBytes(StandardCharsets.US_ASCII));
      record.headers().add("x-correlation-id", "corr-kafka".getBytes(StandardCharsets.US_ASCII));
      producer.send(record).get(15, TimeUnit.SECONDS);
    }
  }

  private void await(String description, java.util.function.BooleanSupplier condition) {
    Instant deadline = Instant.now().plus(Duration.ofSeconds(30));
    while (Instant.now().isBefore(deadline)) {
      if (condition.getAsBoolean()) {
        return;
      }
      try {
        Thread.sleep(100);
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        throw new AssertionError("interrupted waiting for " + description);
      }
    }
    throw new AssertionError("timed out waiting for " + description);
  }

  private boolean tableExists(String table) {
    return jdbc.queryForObject("SELECT to_regclass('public." + table + "')::text", String.class)
        != null;
  }

  @Test
  void consumesOrderedEventsDeduplicatesPoisonIsolationAndDlqAlert() throws Exception {
    await("migrations", () -> tableExists("matches"));
    String good = "vf-kafka-good";
    String sibling = "vf-kafka-sibling";
    String poisonSeries = "vf-kafka-poison";

    Map<String, Object> goodFixture = fixture(good);
    produce(good, JSON.writeValueAsString(goodFixture));
    await(
        "fixture applied",
        () ->
            jdbc.queryForObject(
                    "SELECT count(*) FROM matches WHERE series_id = ?", Integer.class, good)
                == 1);

    Map<String, Object> goodOdds = odds(good, 2, "2.10");
    String oddsJson = JSON.writeValueAsString(goodOdds);
    produce(good, oddsJson);
    produce(good, oddsJson);
    await(
        "odds applied",
        () ->
            jdbc.queryForObject(
                    "SELECT last_applied_sequence FROM matches WHERE series_id = ?",
                    Long.class,
                    good)
                == 2L);
    await(
        "duplicate deduplicated",
        () ->
            jdbc.queryForObject(
                    "SELECT count(*) FROM processed_feed_messages WHERE series_id = ?",
                    Integer.class,
                    good)
                == 2);
    assertThat(
            jdbc.queryForObject(
                "SELECT odds_value FROM market_selections WHERE series_id = ?",
                java.math.BigDecimal.class,
                good))
        .isEqualByComparingTo("2.10");

    // poison event for one series must quarantine only that series and ack its offset
    Map<String, Object> poison = odds(poisonSeries, 2, "2.20");
    poison.put("schemaVersion", 2);
    String poisonMessageId = (String) poison.get("messageId");
    produce(poisonSeries, JSON.writeValueAsString(poison));
    await(
        "poison quarantined",
        () ->
            jdbc.queryForObject(
                    "SELECT count(*) FROM matches WHERE series_id = ? AND quarantined = true",
                    Integer.class,
                    poisonSeries)
                == 1);
    assertThat(
            jdbc.queryForObject(
                "SELECT quarantine_reason FROM matches WHERE series_id = ?",
                String.class,
                poisonSeries))
        .isEqualTo("UNKNOWN_SERIES");
    // subsequent event for poison series buffers in order
    produce(poisonSeries, JSON.writeValueAsString(odds(poisonSeries, 3, "2.30")));
    await(
        "buffered subsequent event",
        () ->
            jdbc.queryForObject(
                    "SELECT count(*) FROM quarantine_buffer WHERE series_id = ?",
                    Integer.class,
                    poisonSeries)
                == 2);

    // sibling on the same topic/partition continues applying after poison offset commit
    produce(sibling, JSON.writeValueAsString(fixture(sibling)));
    produce(sibling, JSON.writeValueAsString(odds(sibling, 2, "3.00")));
    await(
        "sibling applied after poison",
        () ->
            jdbc.queryForObject(
                    "SELECT last_applied_sequence FROM matches WHERE series_id = ?",
                    Long.class,
                    sibling)
                == 2L);
    assertThat(
            jdbc.queryForObject(
                "SELECT quarantined FROM matches WHERE series_id = ?", Boolean.class, sibling))
        .isFalse();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM processed_feed_messages WHERE series_id = ?",
                Integer.class,
                poisonSeries))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM processed_feed_messages WHERE message_id = ?::uuid",
                Integer.class,
                poisonMessageId))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT error_code FROM quarantine_buffer WHERE series_id = ? AND is_quarantine_trigger",
                String.class,
                poisonSeries))
        .isEqualTo("UNSUPPORTED_SCHEMA_VERSION");

    // DLQ relay publishes a real record to the consumer-owned DLQ topic and marks durable row
    assertThat(dlqRelay.relayOnce()).isGreaterThanOrEqualTo(1);
    await(
        "dlq published",
        () ->
            jdbc.queryForObject(
                    "SELECT count(*) FROM quarantine_buffer WHERE series_id = ? AND is_quarantine_trigger AND dlq_published_at IS NOT NULL",
                    Integer.class,
                    poisonSeries)
                == 1);

    Properties consumerProps = new Properties();
    consumerProps.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
    consumerProps.put(ConsumerConfig.GROUP_ID_CONFIG, "dlq-verify-" + UUID.randomUUID());
    consumerProps.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    consumerProps.put(
        ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
    consumerProps.put(
        ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(consumerProps)) {
      consumer.subscribe(List.of(DLQ_TOPIC));
      ConsumerRecord<String, String> found = null;
      Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
      while (found == null && Instant.now().isBefore(deadline)) {
        ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(500));
        for (ConsumerRecord<String, String> record : records) {
          if (poisonSeries.equals(record.key())) {
            found = record;
            break;
          }
        }
      }
      assertThat(found).isNotNull();
      JsonNode payload = JSON.readTree(found.value());
      assertThat(payload.get("alertSchemaVersion").asInt()).isEqualTo(1);
      assertThat(payload.get("seriesId").asString()).isEqualTo(poisonSeries);
      assertThat(payload.get("errorCode").asString()).isEqualTo("UNSUPPORTED_SCHEMA_VERSION");
      assertThat(payload.get("traceId").asString()).hasSize(32);
      assertThat(payload.get("correlationId").asString()).isEqualTo("corr-kafka");
      assertThat(payload.get("originalPayloadTruncated").asBoolean()).isFalse();
      assertThat(found.headers().lastHeader("traceparent")).isNotNull();
    }
  }
}
