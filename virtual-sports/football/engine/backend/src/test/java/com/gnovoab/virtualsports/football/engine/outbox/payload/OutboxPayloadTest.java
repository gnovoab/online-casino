package com.gnovoab.virtualsports.football.engine.outbox.payload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.engine.match.MarketStatus;
import com.gnovoab.virtualsports.football.engine.match.SelectionResultValue;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxEventType;
import com.gnovoab.virtualsports.football.engine.testsupport.NullValues;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("AsyncAPI event payload records — validation and exact JSON wire shapes")
class OutboxPayloadTest {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final String MESSAGE_ID = UUID.randomUUID().toString();
  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");
  private static final Instant LATER = Instant.parse("2026-12-17T12:01:00Z");

  @Test
  @DisplayName("FIXTURE payload serializes exactly the required AsyncAPI fields")
  void fixturePayloadWireShape() {
    FixtureEventPayload payload =
        new FixtureEventPayload(
            1,
            MESSAGE_ID,
            "vf-20261217-001",
            1,
            OutboxEventType.FIXTURE,
            NOW,
            "virtual-league-s1",
            "Virtual Soccer League — Slice 1",
            "Northbridge FC",
            "Riverside Athletic",
            Instant.parse("2026-12-17T13:30:00Z"));
    JsonNode json = MAPPER.readTree(MAPPER.writeValueAsString(payload));

    assertThat(fieldNames(json))
        .containsExactlyInAnyOrder(
            "schemaVersion",
            "messageId",
            "seriesId",
            "sequenceNumber",
            "eventType",
            "occurredAt",
            "competitionId",
            "competitionName",
            "homeTeam",
            "awayTeam",
            "kickoffAt");
    assertThat(json.get("schemaVersion").intValue()).isEqualTo(1);
    assertThat(json.get("sequenceNumber").intValue()).isEqualTo(1);
    assertThat(json.get("eventType").stringValue()).isEqualTo("FIXTURE");
    assertThat(json.get("occurredAt").stringValue()).isEqualTo("2026-12-17T12:00:00Z");
    assertThat(json.get("messageId").isString()).isTrue();
  }

  @Test
  @DisplayName(
      "ODDS payload serializes info, validUntil, oddsVersion, string odds, and typed enums")
  void oddsPayloadWireShape() {
    OddsEventPayload payload =
        new OddsEventPayload(
            1,
            MESSAGE_ID,
            "vf-20261217-001",
            2,
            OutboxEventType.ODDS,
            NOW,
            OddsSnapshotType.PRE_MATCH,
            LATER,
            1,
            new OddsContextInfo("pre-match", "virtual-league-s1", "round-1", "seed-1"),
            List.of(
                new OddsMarket(
                    "1X2",
                    "Match Result (1X2)",
                    MarketStatus.OPEN,
                    List.of(
                        new OddsSelection("HOME", MarketStatus.OPEN, "2.10"),
                        new OddsSelection("DRAW", MarketStatus.OPEN, "3.40"),
                        new OddsSelection("AWAY", MarketStatus.OPEN, "3.25")))));
    JsonNode json = MAPPER.readTree(MAPPER.writeValueAsString(payload));

    assertThat(fieldNames(json))
        .containsExactlyInAnyOrder(
            "schemaVersion",
            "messageId",
            "seriesId",
            "sequenceNumber",
            "eventType",
            "occurredAt",
            "snapshotType",
            "validUntil",
            "oddsVersion",
            "info",
            "markets");
    assertThat(json.get("snapshotType").stringValue()).isEqualTo("PRE_MATCH");
    assertThat(json.get("validUntil").stringValue()).isEqualTo("2026-12-17T12:01:00Z");
    assertThat(fieldNames(json.get("info"))).containsExactlyInAnyOrder("sc", "co", "pl", "plsc");
    JsonNode selection = json.get("markets").get(0).get("selections").get(0);
    assertThat(fieldNames(selection)).containsExactlyInAnyOrder("selectionCode", "status", "odds");
    assertThat(selection.get("odds").isString()).isTrue();
    assertThat(selection.get("odds").stringValue()).isEqualTo("2.10");
    assertThat(selection.get("status").stringValue()).isEqualTo("OPEN");
  }

  @Test
  @DisplayName("RESULT payload serializes typed results and explicit partial flag")
  void resultPayloadWireShape() {
    ResultEventPayload payload =
        new ResultEventPayload(
            1,
            MESSAGE_ID,
            "vf-20261217-001",
            3,
            OutboxEventType.RESULT,
            NOW,
            List.of(
                new SelectionResultOutcome("1X2", "HOME", SelectionResultValue.WON, false),
                new SelectionResultOutcome("1X2", "DRAW", SelectionResultValue.LOST, false),
                new SelectionResultOutcome("1X2", "AWAY", SelectionResultValue.VOID, false)));
    JsonNode json = MAPPER.readTree(MAPPER.writeValueAsString(payload));

    assertThat(fieldNames(json))
        .containsExactlyInAnyOrder(
            "schemaVersion",
            "messageId",
            "seriesId",
            "sequenceNumber",
            "eventType",
            "occurredAt",
            "results");
    JsonNode first = json.get("results").get(0);
    assertThat(fieldNames(first))
        .containsExactlyInAnyOrder("marketId", "selectionCode", "result", "partial");
    assertThat(first.get("result").isString()).isTrue();
    assertThat(first.get("result").stringValue()).isEqualTo("WON");
    assertThat(first.get("partial").isBoolean()).isTrue();
    assertThat(json.get("results").get(2).get("result").stringValue()).isEqualTo("VOID");
  }

  @Test
  @DisplayName("payload records reject schema-incompatible shapes and sequences")
  void payloadValidationRejectsInvalidShapes() {
    assertThatThrownBy(() ->
            new FixtureEventPayload(
                2,
                MESSAGE_ID,
                "vf-1",
                1,
                OutboxEventType.FIXTURE,
                NOW,
                "league",
                "League",
                "A",
                "B",
                LATER))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new FixtureEventPayload(
                1,
                "not-a-uuid",
                "vf-1",
                1,
                OutboxEventType.FIXTURE,
                NOW,
                "league",
                "League",
                "A",
                "B",
                LATER))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new FixtureEventPayload(
                1,
                MESSAGE_ID,
                "vf-1",
                2,
                OutboxEventType.FIXTURE,
                NOW,
                "league",
                "League",
                "A",
                "B",
                LATER))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new FixtureEventPayload(
                1,
                MESSAGE_ID,
                "vf-1",
                1,
                OutboxEventType.ODDS,
                NOW,
                "league",
                "League",
                "A",
                "B",
                LATER))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new OddsEventPayload(
                1,
                MESSAGE_ID,
                "vf-1",
                1,
                OutboxEventType.ODDS,
                NOW,
                OddsSnapshotType.PRE_MATCH,
                LATER,
                1,
                new OddsContextInfo("a", "b", "c", "d"),
                List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new OddsEventPayload(
                1,
                MESSAGE_ID,
                "vf-1",
                2,
                OutboxEventType.ODDS,
                NOW,
                NullValues.nullOddsSnapshotType(),
                LATER,
                1,
                new OddsContextInfo("a", "b", "c", "d"),
                List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new OddsEventPayload(
                1,
                MESSAGE_ID,
                "vf-1",
                2,
                OutboxEventType.ODDS,
                NOW,
                OddsSnapshotType.PRE_MATCH,
                NOW,
                1,
                new OddsContextInfo("a", "b", "c", "d"),
                List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OddsSelection("HOME", MarketStatus.OPEN, "0"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OddsSelection("HOME", NullValues.nullMarketStatus(), "2.00"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OddsMarket("1X2", "Match Result", MarketStatus.OPEN, List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OddsContextInfo("", "b", "c", "d"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new ResultEventPayload(
                1, MESSAGE_ID, "vf-1", 3, OutboxEventType.RESULT, NOW, List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new ResultEventPayload(
                1, MESSAGE_ID, "vf-1", 1, OutboxEventType.RESULT, NOW, List.of(outcome())))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new ResultEventPayload(
                1, MESSAGE_ID, "vf-1", 3, OutboxEventType.ODDS, NOW, List.of(outcome())))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new ResultEventPayload(
                1,
                MESSAGE_ID,
                "vf-1",
                3,
                OutboxEventType.RESULT,
                NullValues.nullInstant(),
                List.of(outcome())))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new ResultEventPayload(
                1, MESSAGE_ID, "vf-1", 3, OutboxEventType.RESULT, NOW, NullValues.nullList()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new OddsEventPayload(
                1,
                MESSAGE_ID,
                "vf-1",
                1,
                OutboxEventType.ODDS,
                NOW,
                OddsSnapshotType.PRE_MATCH,
                LATER,
                1,
                new OddsContextInfo("a", "b", "c", "d"),
                List.of(market())))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new OddsEventPayload(
                1,
                MESSAGE_ID,
                "vf-1",
                2,
                OutboxEventType.RESULT,
                NOW,
                OddsSnapshotType.PRE_MATCH,
                LATER,
                1,
                new OddsContextInfo("a", "b", "c", "d"),
                List.of(market())))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new OddsEventPayload(
                1,
                MESSAGE_ID,
                "vf-1",
                2,
                OutboxEventType.ODDS,
                NullValues.nullInstant(),
                OddsSnapshotType.PRE_MATCH,
                LATER,
                1,
                new OddsContextInfo("a", "b", "c", "d"),
                List.of(market())))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new OddsEventPayload(
                1,
                MESSAGE_ID,
                "vf-1",
                2,
                OutboxEventType.ODDS,
                NOW,
                OddsSnapshotType.PRE_MATCH,
                NullValues.nullInstant(),
                1,
                new OddsContextInfo("a", "b", "c", "d"),
                List.of(market())))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new OddsEventPayload(
                1,
                MESSAGE_ID,
                "vf-1",
                2,
                OutboxEventType.ODDS,
                NOW,
                OddsSnapshotType.PRE_MATCH,
                LATER,
                0,
                new OddsContextInfo("a", "b", "c", "d"),
                List.of(market())))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new OddsEventPayload(
                1,
                MESSAGE_ID,
                "vf-1",
                2,
                OutboxEventType.ODDS,
                NOW,
                OddsSnapshotType.PRE_MATCH,
                LATER,
                1,
                NullValues.nullOddsContextInfo(),
                List.of(market())))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new OddsEventPayload(
                1,
                MESSAGE_ID,
                "vf-1",
                2,
                OutboxEventType.ODDS,
                NOW,
                OddsSnapshotType.PRE_MATCH,
                LATER,
                1,
                new OddsContextInfo("a", "b", "c", "d"),
                NullValues.nullList()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new OddsMarket(
                "1X2", "Match Result", NullValues.nullMarketStatus(), List.of(selection())))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new OddsMarket("1X2", "Match Result", MarketStatus.OPEN, NullValues.nullList()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OddsSelection("HOME", MarketStatus.OPEN, NullValues.nullString()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new FixtureEventPayload(
                1,
                MESSAGE_ID,
                "vf-1",
                1,
                OutboxEventType.FIXTURE,
                NullValues.nullInstant(),
                "league",
                "League",
                "A",
                "B",
                LATER))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new SelectionResultOutcome("1X2", "HOME", NullValues.nullSelectionResultValue(), false))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WireValidation.requireId("../bad", "field"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WireValidation.requireDecimalOdds("01.00", "odds"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> WireValidation.requireUuid("nope", "messageId"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OddsSelection("HOME", MarketStatus.OPEN, "2.12345"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("serialized payload field names contain no operator/player/wallet/bet concepts")
  void payloadsContainNoForbiddenConcepts() {
    FixtureEventPayload fixture =
        new FixtureEventPayload(
            1,
            MESSAGE_ID,
            "vf-20261217-001",
            1,
            OutboxEventType.FIXTURE,
            NOW,
            "virtual-league-s1",
            "Virtual Soccer League — Slice 1",
            "Northbridge FC",
            "Riverside Athletic",
            LATER);
    Set<String> forbidden =
        Set.of("player", "wallet", "bet", "casino", "currency", "selfexclusion");
    List<String> names =
        new ArrayList<>(fieldNames(MAPPER.readTree(MAPPER.writeValueAsString(fixture))));
    assertThat(names)
        .allSatisfy(name -> assertThat(forbidden).doesNotContain(name.toLowerCase(Locale.ROOT)));
  }

  private static OddsSelection selection() {
    return new OddsSelection("HOME", MarketStatus.OPEN, "2.10");
  }

  private static OddsMarket market() {
    return new OddsMarket("1X2", "Match Result (1X2)", MarketStatus.OPEN, List.of(selection()));
  }

  private static SelectionResultOutcome outcome() {
    return new SelectionResultOutcome("1X2", "HOME", SelectionResultValue.WON, false);
  }

  private static List<String> fieldNames(JsonNode node) {
    return node.properties().stream().map(java.util.Map.Entry::getKey).toList();
  }
}
