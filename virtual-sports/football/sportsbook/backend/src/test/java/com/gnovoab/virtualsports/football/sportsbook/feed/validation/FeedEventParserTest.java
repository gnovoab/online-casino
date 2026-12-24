package com.gnovoab.virtualsports.football.sportsbook.feed.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.sportsbook.feed.DlqErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedEvent;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedPoisonException;
import com.gnovoab.virtualsports.football.sportsbook.feed.FixtureEvent;
import com.gnovoab.virtualsports.football.sportsbook.feed.OddsEvent;
import com.gnovoab.virtualsports.football.sportsbook.feed.ResultEvent;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultValue;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

@SuppressWarnings("NullAway")
class FeedEventParserTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String SERIES = "vf-20261217-001";
  private final FeedEventParser parser = new FeedEventParser();

  private static Map<String, Object> common(String eventType, long seq) {
    Map<String, Object> map = new LinkedHashMap<>();
    map.put("schemaVersion", 1);
    map.put("messageId", UUID.randomUUID().toString());
    map.put("seriesId", SERIES);
    map.put("sequenceNumber", seq);
    map.put("eventType", eventType);
    map.put("occurredAt", "2026-12-17T12:00:00Z");
    return map;
  }

  private static Map<String, Object> fixtureMap() {
    Map<String, Object> map = common("FIXTURE", 1);
    map.put("competitionId", "virtual-league-s1");
    map.put("competitionName", "Virtual Soccer League");
    map.put("homeTeam", "Home FC");
    map.put("awayTeam", "Away FC");
    map.put("kickoffAt", "2026-12-17T13:30:00Z");
    return map;
  }

  private static Map<String, Object> selectionMap(String code, String status, Object odds) {
    Map<String, Object> map = new LinkedHashMap<>();
    map.put("selectionCode", code);
    map.put("status", status);
    map.put("odds", odds);
    return map;
  }

  private static Map<String, Object> marketMap() {
    Map<String, Object> map = new LinkedHashMap<>();
    map.put("marketId", "1X2");
    map.put("name", "Match Result");
    map.put("status", "OPEN");
    List<Object> selections = new ArrayList<>();
    selections.add(selectionMap("HOME", "OPEN", "2.10"));
    selections.add(selectionMap("DRAW", "SUSPENDED", "3.4"));
    selections.add(selectionMap("AWAY", "CLOSED", "3.25"));
    map.put("selections", selections);
    return map;
  }

  private static Map<String, Object> infoMap() {
    Map<String, Object> info = new LinkedHashMap<>();
    info.put("sc", "pre-match");
    info.put("co", "virtual-league-s1");
    info.put("pl", "round-1");
    info.put("plsc", "seed-smoke");
    return info;
  }

  private static Map<String, Object> oddsMap() {
    Map<String, Object> map = common("ODDS", 2);
    map.put("snapshotType", "PRE_MATCH");
    map.put("validUntil", "2026-12-17T12:06:00Z");
    map.put("oddsVersion", 1);
    map.put("info", infoMap());
    map.put("markets", List.of(marketMap()));
    return map;
  }

  private static Map<String, Object> outcomeMap(String code, String result) {
    Map<String, Object> map = new LinkedHashMap<>();
    map.put("marketId", "1X2");
    map.put("selectionCode", code);
    map.put("result", result);
    map.put("partial", false);
    return map;
  }

  private static Map<String, Object> resultMap() {
    Map<String, Object> map = common("RESULT", 3);
    map.put("results", List.of(outcomeMap("HOME", "WON"), outcomeMap("DRAW", "LOST")));
    return map;
  }

  private FeedEvent parse(Map<String, Object> map) {
    return parser.parse(SERIES, JSON.writeValueAsBytes(map));
  }

  private DlqErrorCode poison(Map<String, Object> map) {
    try {
      parse(map);
      throw new AssertionError("expected poison");
    } catch (FeedPoisonException ex) {
      return ex.errorCode();
    }
  }

  private void assertCode(Map<String, Object> map, DlqErrorCode expected) {
    assertThat(poison(map)).isEqualTo(expected);
  }

  @Test
  void parsesValidEvents() {
    FixtureEvent fixture = (FixtureEvent) parse(fixtureMap());
    assertThat(fixture.eventType().name()).isEqualTo("FIXTURE");
    assertThat(fixture.kickoffAt()).isNotNull();
    assertThat(fixture.homeTeam()).isEqualTo("Home FC");
    OddsEvent odds = (OddsEvent) parse(oddsMap());
    assertThat(odds.eventType().name()).isEqualTo("ODDS");
    assertThat(odds.markets()).hasSize(1);
    assertThat(odds.markets().get(0).selections().get(0).odds()).isEqualByComparingTo("2.10");
    assertThat(odds.markets().get(0).selections().get(1).status())
        .isEqualTo(SelectionStatus.SUSPENDED);
    assertThat(odds.markets().get(0).selections().get(2).status())
        .isEqualTo(SelectionStatus.CLOSED);
    ResultEvent result = (ResultEvent) parse(resultMap());
    assertThat(result.eventType().name()).isEqualTo("RESULT");
    assertThat(result.results().get(0).result()).isEqualTo(SelectionResultValue.WON);
    assertThat(result.results().get(0).partial()).isFalse();
  }

  @Test
  void rejectsInvalidJsonAndShape() {
    assertThatThrownBy(() -> parser.parse(SERIES, "not-json".getBytes(StandardCharsets.UTF_8)))
        .isInstanceOf(FeedPoisonException.class)
        .extracting(ex -> ((FeedPoisonException) ex).errorCode())
        .isEqualTo(DlqErrorCode.INVALID_JSON);
    assertThatThrownBy(() -> parser.parse(SERIES, "[]".getBytes(StandardCharsets.UTF_8)))
        .isInstanceOf(FeedPoisonException.class)
        .extracting(ex -> ((FeedPoisonException) ex).errorCode())
        .isEqualTo(DlqErrorCode.INVALID_JSON);
    assertThatThrownBy(
            () -> parser.parse(SERIES, "{\"a\":1,\"a\":2}".getBytes(StandardCharsets.UTF_8)))
        .isInstanceOf(FeedPoisonException.class);
  }

  @Test
  void rejectsDeeplyNestedAndOversizedDocuments() {
    assertThatThrownBy(() ->
            parser.parse(
                SERIES,
                ("{\"a\":" + "{\"a\":".repeat(25) + "1" + "}".repeat(25) + "}")
                    .getBytes(StandardCharsets.UTF_8)))
        .isInstanceOf(FeedPoisonException.class)
        .extracting(ex -> ((FeedPoisonException) ex).errorCode())
        .isEqualTo(DlqErrorCode.INVALID_JSON);
    byte[] oversized =
        ("{\"pad\":\"" + "a".repeat(140000) + "\"}").getBytes(StandardCharsets.UTF_8);
    assertThatThrownBy(() -> parser.parse(SERIES, oversized))
        .isInstanceOf(FeedPoisonException.class)
        .extracting(ex -> ((FeedPoisonException) ex).errorCode())
        .isEqualTo(DlqErrorCode.INVALID_JSON);
  }

  @Test
  void validatesEnvelopeFields() {
    Map<String, Object> noSchema = fixtureMap();
    noSchema.remove("schemaVersion");
    assertCode(noSchema, DlqErrorCode.MISSING_REQUIRED_FIELD);
    Map<String, Object> stringSchema = fixtureMap();
    stringSchema.put("schemaVersion", "1");
    assertCode(stringSchema, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> futureSchema = fixtureMap();
    futureSchema.put("schemaVersion", 2);
    assertCode(futureSchema, DlqErrorCode.UNSUPPORTED_SCHEMA_VERSION);
    Map<String, Object> noMessage = fixtureMap();
    noMessage.remove("messageId");
    assertCode(noMessage, DlqErrorCode.MISSING_REQUIRED_FIELD);
    Map<String, Object> badMessage = fixtureMap();
    badMessage.put("messageId", 5);
    assertCode(badMessage, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> badUuid = fixtureMap();
    badUuid.put("messageId", "not-a-uuid");
    assertCode(badUuid, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> noSeries = fixtureMap();
    noSeries.remove("seriesId");
    assertCode(noSeries, DlqErrorCode.MISSING_REQUIRED_FIELD);
    Map<String, Object> badSeries = fixtureMap();
    badSeries.put("seriesId", "-bad");
    assertCode(badSeries, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> otherSeries = fixtureMap();
    otherSeries.put("seriesId", "vf-other");
    assertCode(otherSeries, DlqErrorCode.SEMANTIC_VALIDATION_ERROR);
    Map<String, Object> noSeq = fixtureMap();
    noSeq.remove("sequenceNumber");
    assertCode(noSeq, DlqErrorCode.MISSING_REQUIRED_FIELD);
    Map<String, Object> zeroSeq = fixtureMap();
    zeroSeq.put("sequenceNumber", 0);
    assertCode(zeroSeq, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> floatSeq = fixtureMap();
    floatSeq.put("sequenceNumber", 1.5);
    assertCode(floatSeq, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> noOccurred = fixtureMap();
    noOccurred.remove("occurredAt");
    assertCode(noOccurred, DlqErrorCode.MISSING_REQUIRED_FIELD);
    Map<String, Object> badOccurred = fixtureMap();
    badOccurred.put("occurredAt", "yesterday");
    assertCode(badOccurred, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> noType = fixtureMap();
    noType.remove("eventType");
    assertCode(noType, DlqErrorCode.MISSING_REQUIRED_FIELD);
    Map<String, Object> badType = fixtureMap();
    badType.put("eventType", "MATCH_STATUS");
    assertCode(badType, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> unknown = fixtureMap();
    unknown.put("extra", "x");
    assertCode(unknown, DlqErrorCode.INVALID_EVENT_SCHEMA);
  }

  @Test
  void validatesFixtureFields() {
    Map<String, Object> wrongSeq = fixtureMap();
    wrongSeq.put("sequenceNumber", 2);
    assertCode(wrongSeq, DlqErrorCode.SEMANTIC_VALIDATION_ERROR);
    for (String field :
        List.of("competitionId", "competitionName", "homeTeam", "awayTeam", "kickoffAt")) {
      Map<String, Object> missing = fixtureMap();
      missing.remove(field);
      assertCode(missing, DlqErrorCode.MISSING_REQUIRED_FIELD);
    }
    Map<String, Object> badId = fixtureMap();
    badId.put("competitionId", "_bad");
    assertCode(badId, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> longName = fixtureMap();
    longName.put("homeTeam", "x".repeat(129));
    assertCode(longName, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> badTime = fixtureMap();
    badTime.put("kickoffAt", "not-time");
    assertCode(badTime, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> blank = fixtureMap();
    blank.put("awayTeam", " ");
    assertCode(blank, DlqErrorCode.INVALID_EVENT_SCHEMA);
  }

  @Test
  void validatesOddsFields() {
    Map<String, Object> wrongSeq = oddsMap();
    wrongSeq.put("sequenceNumber", 1);
    assertCode(wrongSeq, DlqErrorCode.SEMANTIC_VALIDATION_ERROR);
    Map<String, Object> badSnapshot = oddsMap();
    badSnapshot.put("snapshotType", "LIVE");
    assertCode(badSnapshot, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> missingSnapshot = oddsMap();
    missingSnapshot.remove("snapshotType");
    assertCode(missingSnapshot, DlqErrorCode.MISSING_REQUIRED_FIELD);
    Map<String, Object> badValidUntil = oddsMap();
    badValidUntil.put("validUntil", "nope");
    assertCode(badValidUntil, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> missingValidUntil = oddsMap();
    missingValidUntil.remove("validUntil");
    assertCode(missingValidUntil, DlqErrorCode.MISSING_REQUIRED_FIELD);
    Map<String, Object> zeroVersion = oddsMap();
    zeroVersion.put("oddsVersion", 0);
    assertCode(zeroVersion, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> missingInfo = oddsMap();
    missingInfo.remove("info");
    assertCode(missingInfo, DlqErrorCode.MISSING_REQUIRED_FIELD);
    Map<String, Object> badInfoType = oddsMap();
    badInfoType.put("info", "x");
    assertCode(badInfoType, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> infoExtra = oddsMap();
    @SuppressWarnings("unchecked")
    Map<String, Object> info = new LinkedHashMap<>((Map<String, Object>) infoExtra.get("info"));
    info.put("extra", "x");
    infoExtra.put("info", info);
    assertCode(infoExtra, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> infoMissing = oddsMap();
    @SuppressWarnings("unchecked")
    Map<String, Object> info2 = new LinkedHashMap<>((Map<String, Object>) infoMissing.get("info"));
    info2.remove("sc");
    infoMissing.put("info", info2);
    assertCode(infoMissing, DlqErrorCode.MISSING_REQUIRED_FIELD);
    Map<String, Object> infoLong = oddsMap();
    @SuppressWarnings("unchecked")
    Map<String, Object> info3 = new LinkedHashMap<>((Map<String, Object>) infoLong.get("info"));
    info3.put("co", "x".repeat(129));
    infoLong.put("info", info3);
    assertCode(infoLong, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> missingMarkets = oddsMap();
    missingMarkets.remove("markets");
    assertCode(missingMarkets, DlqErrorCode.MISSING_REQUIRED_FIELD);
    Map<String, Object> emptyMarkets = oddsMap();
    emptyMarkets.put("markets", List.of());
    assertCode(emptyMarkets, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> nonArrayMarkets = oddsMap();
    nonArrayMarkets.put("markets", "x");
    assertCode(nonArrayMarkets, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> marketNotObject = oddsMap();
    marketNotObject.put("markets", List.of("x"));
    assertCode(marketNotObject, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> duplicateMarket = oddsMap();
    duplicateMarket.put("markets", List.of(marketMap(), marketMap()));
    assertCode(duplicateMarket, DlqErrorCode.SEMANTIC_VALIDATION_ERROR);
  }

  @Test
  void validatesMarketAndSelectionShapes() {
    Map<String, Object> marketUnknown = oddsMap();
    Map<String, Object> market = new LinkedHashMap<>(marketMap());
    market.put("extra", "x");
    marketUnknown.put("markets", List.of(market));
    assertCode(marketUnknown, DlqErrorCode.INVALID_EVENT_SCHEMA);

    Map<String, Object> marketMissingId = oddsMap();
    Map<String, Object> marketNoId = new LinkedHashMap<>(marketMap());
    marketNoId.remove("marketId");
    marketMissingId.put("markets", List.of(marketNoId));
    assertCode(marketMissingId, DlqErrorCode.MISSING_REQUIRED_FIELD);

    Map<String, Object> marketBadStatus = oddsMap();
    Map<String, Object> marketStatus = new LinkedHashMap<>(marketMap());
    marketStatus.put("status", "PAUSED");
    marketBadStatus.put("markets", List.of(marketStatus));
    assertCode(marketBadStatus, DlqErrorCode.INVALID_EVENT_SCHEMA);

    Map<String, Object> marketNoSelections = oddsMap();
    Map<String, Object> marketSelections = new LinkedHashMap<>(marketMap());
    marketSelections.remove("selections");
    marketNoSelections.put("markets", List.of(marketSelections));
    assertCode(marketNoSelections, DlqErrorCode.MISSING_REQUIRED_FIELD);

    Map<String, Object> marketEmptySelections = oddsMap();
    Map<String, Object> marketEmpty = new LinkedHashMap<>(marketMap());
    marketEmpty.put("selections", List.of());
    marketEmptySelections.put("markets", List.of(marketEmpty));
    assertCode(marketEmptySelections, DlqErrorCode.INVALID_EVENT_SCHEMA);

    Map<String, Object> selectionNotObject = oddsMap();
    Map<String, Object> marketBadSel = new LinkedHashMap<>(marketMap());
    marketBadSel.put("selections", List.of("x"));
    selectionNotObject.put("markets", List.of(marketBadSel));
    assertCode(selectionNotObject, DlqErrorCode.INVALID_EVENT_SCHEMA);

    Map<String, Object> selectionUnknown = oddsMap();
    Map<String, Object> selUnknown = new LinkedHashMap<>(selectionMap("HOME", "OPEN", "2.0"));
    selUnknown.put("extra", "x");
    Map<String, Object> marketSelUnknown = new LinkedHashMap<>(marketMap());
    marketSelUnknown.put("selections", List.of(selUnknown));
    selectionUnknown.put("markets", List.of(marketSelUnknown));
    assertCode(selectionUnknown, DlqErrorCode.INVALID_EVENT_SCHEMA);

    Map<String, Object> selectionDup = oddsMap();
    Map<String, Object> marketSelDup = new LinkedHashMap<>(marketMap());
    marketSelDup.put(
        "selections",
        List.of(selectionMap("HOME", "OPEN", "2.0"), selectionMap("HOME", "OPEN", "2.1")));
    selectionDup.put("markets", List.of(marketSelDup));
    assertCode(selectionDup, DlqErrorCode.SEMANTIC_VALIDATION_ERROR);

    Map<String, Object> selectionMissingOdds = oddsMap();
    Map<String, Object> selNoOdds = new LinkedHashMap<>(selectionMap("HOME", "OPEN", "2.0"));
    selNoOdds.remove("odds");
    Map<String, Object> marketNoOdds = new LinkedHashMap<>(marketMap());
    marketNoOdds.put("selections", List.of(selNoOdds));
    selectionMissingOdds.put("markets", List.of(marketNoOdds));
    assertCode(selectionMissingOdds, DlqErrorCode.MISSING_REQUIRED_FIELD);

    for (Object badOdds : List.of(2.1, "0", "0.5", "1e2", "2.12345", "abc", "-2")) {
      Map<String, Object> badOddsMap = oddsMap();
      Map<String, Object> marketBadOdds = new LinkedHashMap<>(marketMap());
      marketBadOdds.put("selections", List.of(selectionMap("HOME", "OPEN", badOdds)));
      badOddsMap.put("markets", List.of(marketBadOdds));
      assertCode(badOddsMap, DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
    Map<String, Object> badStatus = oddsMap();
    Map<String, Object> marketBadSelStatus = new LinkedHashMap<>(marketMap());
    marketBadSelStatus.put("selections", List.of(selectionMap("HOME", "PAUSED", "2.0")));
    badStatus.put("markets", List.of(marketBadSelStatus));
    assertCode(badStatus, DlqErrorCode.INVALID_EVENT_SCHEMA);
  }

  @Test
  void validatesResultFields() {
    Map<String, Object> wrongSeq = resultMap();
    wrongSeq.put("sequenceNumber", 1);
    assertCode(wrongSeq, DlqErrorCode.SEMANTIC_VALIDATION_ERROR);
    Map<String, Object> missingResults = resultMap();
    missingResults.remove("results");
    assertCode(missingResults, DlqErrorCode.MISSING_REQUIRED_FIELD);
    Map<String, Object> emptyResults = resultMap();
    emptyResults.put("results", List.of());
    assertCode(emptyResults, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> nonArray = resultMap();
    nonArray.put("results", "x");
    assertCode(nonArray, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> notObject = resultMap();
    notObject.put("results", List.of("x"));
    assertCode(notObject, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> unknownField = resultMap();
    Map<String, Object> outcome = new LinkedHashMap<>(outcomeMap("HOME", "WON"));
    outcome.put("extra", "x");
    unknownField.put("results", List.of(outcome));
    assertCode(unknownField, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> badResult = resultMap();
    badResult.put("results", List.of(outcomeMap("HOME", "1")));
    assertCode(badResult, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> missingPartial = resultMap();
    Map<String, Object> noPartial = new LinkedHashMap<>(outcomeMap("HOME", "WON"));
    noPartial.remove("partial");
    missingPartial.put("results", List.of(noPartial));
    assertCode(missingPartial, DlqErrorCode.MISSING_REQUIRED_FIELD);
    Map<String, Object> badPartial = resultMap();
    Map<String, Object> wrongPartial = new LinkedHashMap<>(outcomeMap("HOME", "WON"));
    wrongPartial.put("partial", "false");
    badPartial.put("results", List.of(wrongPartial));
    assertCode(badPartial, DlqErrorCode.INVALID_EVENT_SCHEMA);
    Map<String, Object> dup = resultMap();
    dup.put("results", List.of(outcomeMap("HOME", "WON"), outcomeMap("HOME", "LOST")));
    assertCode(dup, DlqErrorCode.SEMANTIC_VALIDATION_ERROR);
  }

  @Test
  void poisonCarriesBestEffortMetadataWithoutRawValues() {
    Map<String, Object> map = oddsMap();
    map.put("eventType", "BOGUS");
    try {
      parse(map);
      throw new AssertionError("expected poison");
    } catch (FeedPoisonException ex) {
      assertThat(ex.errorCode()).isEqualTo(DlqErrorCode.INVALID_EVENT_SCHEMA);
      assertThat(ex.messageId()).isNotNull();
      assertThat(ex.sequenceNumber()).isEqualTo(2L);
      assertThat(ex.schemaVersion()).isEqualTo(1);
    }
    try {
      parser.parse(SERIES, new byte[] {1, 2});
      throw new AssertionError("expected poison");
    } catch (FeedPoisonException ex) {
      assertThat(ex.messageId()).isNull();
      assertThat(ex.sequenceNumber()).isNull();
      assertThat(ex.schemaVersion()).isNull();
    }
  }
}
