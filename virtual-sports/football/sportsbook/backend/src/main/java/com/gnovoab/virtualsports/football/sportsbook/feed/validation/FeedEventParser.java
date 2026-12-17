package com.gnovoab.virtualsports.football.sportsbook.feed.validation;

import com.gnovoab.virtualsports.football.sportsbook.feed.DlqErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedEvent;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedEventType;
import com.gnovoab.virtualsports.football.sportsbook.feed.FeedPoisonException;
import com.gnovoab.virtualsports.football.sportsbook.feed.FixtureEvent;
import com.gnovoab.virtualsports.football.sportsbook.feed.OddsEvent;
import com.gnovoab.virtualsports.football.sportsbook.feed.ResultEvent;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultValue;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Strict contract parser/guard for FIXTURE, pre-match ODDS and RESULT events. Contract violations
 * throw deterministic {@link FeedPoisonException} with static classification codes only.
 */
@Component
public class FeedEventParser {

  public static final int SUPPORTED_SCHEMA_VERSION = 1;
  private static final Pattern ID_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$");
  private static final Pattern ODDS_PATTERN =
      Pattern.compile("^(?:[1-9][0-9]*)(?:\\.[0-9]{1,4})?$");

  private static final Set<String> COMMON_FIELDS =
      Set.of("schemaVersion", "messageId", "seriesId", "sequenceNumber", "eventType", "occurredAt");
  private static final Set<String> FIXTURE_FIELDS =
      Set.of("competitionId", "competitionName", "homeTeam", "awayTeam", "kickoffAt");
  private static final Set<String> ODDS_FIELDS =
      Set.of("snapshotType", "validUntil", "oddsVersion", "info", "markets");
  private static final Set<String> INFO_FIELDS = Set.of("sc", "co", "pl", "plsc");
  private static final Set<String> MARKET_FIELDS =
      Set.of("marketId", "name", "status", "selections");
  private static final Set<String> SELECTION_FIELDS = Set.of("selectionCode", "status", "odds");
  private static final Set<String> RESULT_FIELDS = Set.of("results");
  private static final Set<String> OUTCOME_FIELDS =
      Set.of("marketId", "selectionCode", "result", "partial");

  private final JsonMapper strictMapper;

  public FeedEventParser() {
    JsonFactory factory =
        JsonFactory.builder()
            .streamReadConstraints(
                StreamReadConstraints.builder()
                    .maxNestingDepth(20)
                    .maxStringLength(4096)
                    .maxNameLength(256)
                    .maxDocumentLength(131072)
                    .build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();
    this.strictMapper = JsonMapper.builder(factory).build();
  }

  public FeedEvent parse(String expectedSeriesId, byte[] payload) {
    JsonNode root;
    try {
      root = strictMapper.readTree(payload);
    } catch (JacksonException ex) {
      throw new FeedPoisonException(DlqErrorCode.INVALID_JSON, null, null, null);
    }
    if (root == null || !root.isObject()) {
      throw new FeedPoisonException(DlqErrorCode.INVALID_JSON, null, null, null);
    }
    Metadata metadata = Metadata.from(root);
    // schemaVersion is validated first so unknown versions are classified accurately.
    JsonNode schemaNode = root.get("schemaVersion");
    if (schemaNode == null) {
      throw metadata.poison(DlqErrorCode.MISSING_REQUIRED_FIELD);
    }
    if (!schemaNode.isIntegralNumber()) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
    if (schemaNode.asInt() != SUPPORTED_SCHEMA_VERSION) {
      throw metadata.poison(DlqErrorCode.UNSUPPORTED_SCHEMA_VERSION);
    }
    requireText(root, metadata, "messageId");
    UUID messageId = parseUuid(requiredText(root, metadata, "messageId"), metadata);
    metadata = metadata.withMessageId(messageId);
    String seriesId = requiredText(root, metadata, "seriesId");
    if (!ID_PATTERN.matcher(seriesId).matches()) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
    if (!seriesId.equals(expectedSeriesId)) {
      throw metadata.poison(DlqErrorCode.SEMANTIC_VALIDATION_ERROR);
    }
    long sequenceNumber = requiredPositiveLong(root, metadata, "sequenceNumber");
    metadata = metadata.withSequenceNumber(sequenceNumber);
    Instant occurredAt = requiredInstant(root, metadata, "occurredAt");
    String eventTypeValue = requiredText(root, metadata, "eventType");
    FeedEventType eventType;
    try {
      eventType = FeedEventType.valueOf(eventTypeValue);
    } catch (IllegalArgumentException ex) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
    return switch (eventType) {
      case FIXTURE -> parseFixture(root, metadata, messageId, seriesId, sequenceNumber, occurredAt);
      case ODDS -> parseOdds(root, metadata, messageId, seriesId, sequenceNumber, occurredAt);
      case RESULT -> parseResult(root, metadata, messageId, seriesId, sequenceNumber, occurredAt);
    };
  }

  private FixtureEvent parseFixture(
      JsonNode root,
      Metadata metadata,
      UUID messageId,
      String seriesId,
      long sequenceNumber,
      Instant occurredAt) {
    rejectUnknownFields(root, metadata, union(COMMON_FIELDS, FIXTURE_FIELDS));
    if (sequenceNumber != 1L) {
      throw metadata.poison(DlqErrorCode.SEMANTIC_VALIDATION_ERROR);
    }
    String competitionId = requiredId(root, metadata, "competitionId");
    String competitionName = requiredBoundedText(root, metadata, "competitionName", 128);
    String homeTeam = requiredBoundedText(root, metadata, "homeTeam", 128);
    String awayTeam = requiredBoundedText(root, metadata, "awayTeam", 128);
    Instant kickoffAt = requiredInstant(root, metadata, "kickoffAt");
    return new FixtureEvent(
        1,
        messageId,
        seriesId,
        sequenceNumber,
        occurredAt,
        competitionId,
        competitionName,
        homeTeam,
        awayTeam,
        kickoffAt);
  }

  private OddsEvent parseOdds(
      JsonNode root,
      Metadata metadata,
      UUID messageId,
      String seriesId,
      long sequenceNumber,
      Instant occurredAt) {
    rejectUnknownFields(root, metadata, union(COMMON_FIELDS, ODDS_FIELDS));
    if (sequenceNumber < 2L) {
      throw metadata.poison(DlqErrorCode.SEMANTIC_VALIDATION_ERROR);
    }
    String snapshotType = requiredText(root, metadata, "snapshotType");
    if (!"PRE_MATCH".equals(snapshotType)) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
    Instant validUntil = requiredInstant(root, metadata, "validUntil");
    long oddsVersion = requiredPositiveLong(root, metadata, "oddsVersion");
    JsonNode info = requiredObject(root, metadata, "info");
    rejectUnknownFields(info, metadata, INFO_FIELDS);
    for (String field : INFO_FIELDS) {
      requiredBoundedText(info, metadata, field, 128);
    }
    JsonNode marketsNode = root.get("markets");
    if (marketsNode == null) {
      throw metadata.poison(DlqErrorCode.MISSING_REQUIRED_FIELD);
    }
    if (!marketsNode.isArray() || marketsNode.isEmpty()) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
    List<OddsEvent.MarketSnapshot> markets = new ArrayList<>();
    Set<String> seenMarketIds = new HashSet<>();
    for (JsonNode marketNode : marketsNode) {
      if (!marketNode.isObject()) {
        throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
      }
      rejectUnknownFields(marketNode, metadata, MARKET_FIELDS);
      String marketId = requiredId(marketNode, metadata, "marketId");
      if (!seenMarketIds.add(marketId)) {
        throw metadata.poison(DlqErrorCode.SEMANTIC_VALIDATION_ERROR);
      }
      String name = requiredBoundedText(marketNode, metadata, "name", 128);
      SelectionStatus marketStatus = requiredStatus(marketNode, metadata, "status");
      JsonNode selectionsNode = marketNode.get("selections");
      if (selectionsNode == null) {
        throw metadata.poison(DlqErrorCode.MISSING_REQUIRED_FIELD);
      }
      if (!selectionsNode.isArray() || selectionsNode.isEmpty()) {
        throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
      }
      List<OddsEvent.SelectionSnapshot> selections = new ArrayList<>();
      Set<String> seenSelections = new HashSet<>();
      for (JsonNode selectionNode : selectionsNode) {
        if (!selectionNode.isObject()) {
          throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
        }
        rejectUnknownFields(selectionNode, metadata, SELECTION_FIELDS);
        String selectionCode = requiredId(selectionNode, metadata, "selectionCode");
        if (!seenSelections.add(selectionCode)) {
          throw metadata.poison(DlqErrorCode.SEMANTIC_VALIDATION_ERROR);
        }
        SelectionStatus selectionStatus = requiredStatus(selectionNode, metadata, "status");
        BigDecimal odds = requiredOdds(selectionNode, metadata, "odds");
        selections.add(new OddsEvent.SelectionSnapshot(selectionCode, selectionStatus, odds));
      }
      markets.add(new OddsEvent.MarketSnapshot(marketId, name, marketStatus, selections));
    }
    return new OddsEvent(
        1, messageId, seriesId, sequenceNumber, occurredAt, validUntil, oddsVersion, markets);
  }

  private ResultEvent parseResult(
      JsonNode root,
      Metadata metadata,
      UUID messageId,
      String seriesId,
      long sequenceNumber,
      Instant occurredAt) {
    rejectUnknownFields(root, metadata, union(COMMON_FIELDS, RESULT_FIELDS));
    if (sequenceNumber < 2L) {
      throw metadata.poison(DlqErrorCode.SEMANTIC_VALIDATION_ERROR);
    }
    JsonNode resultsNode = root.get("results");
    if (resultsNode == null) {
      throw metadata.poison(DlqErrorCode.MISSING_REQUIRED_FIELD);
    }
    if (!resultsNode.isArray() || resultsNode.isEmpty()) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
    List<ResultEvent.SelectionOutcome> outcomes = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (JsonNode outcomeNode : resultsNode) {
      if (!outcomeNode.isObject()) {
        throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
      }
      rejectUnknownFields(outcomeNode, metadata, OUTCOME_FIELDS);
      String marketId = requiredId(outcomeNode, metadata, "marketId");
      String selectionCode = requiredId(outcomeNode, metadata, "selectionCode");
      if (!seen.add(marketId + "|" + selectionCode)) {
        throw metadata.poison(DlqErrorCode.SEMANTIC_VALIDATION_ERROR);
      }
      String resultValue = requiredText(outcomeNode, metadata, "result");
      SelectionResultValue result;
      try {
        result = SelectionResultValue.valueOf(resultValue);
      } catch (IllegalArgumentException ex) {
        throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
      }
      JsonNode partialNode = outcomeNode.get("partial");
      if (partialNode == null) {
        throw metadata.poison(DlqErrorCode.MISSING_REQUIRED_FIELD);
      }
      if (!partialNode.isBoolean()) {
        throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
      }
      outcomes.add(
          new ResultEvent.SelectionOutcome(
              marketId, selectionCode, result, partialNode.asBoolean()));
    }
    return new ResultEvent(1, messageId, seriesId, sequenceNumber, occurredAt, outcomes);
  }

  private static void rejectUnknownFields(JsonNode node, Metadata metadata, Set<String> allowed) {
    for (String name : node.propertyNames()) {
      if (!allowed.contains(name)) {
        throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
      }
    }
  }

  private static Set<String> union(Set<String> first, Set<String> second) {
    Set<String> all = new HashSet<>(first);
    all.addAll(second);
    return all;
  }

  private static void requireText(JsonNode node, Metadata metadata, String field) {
    JsonNode value = node.get(field);
    if (value == null) {
      throw metadata.poison(DlqErrorCode.MISSING_REQUIRED_FIELD);
    }
    if (!value.isString()) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
  }

  private static String requiredText(JsonNode node, Metadata metadata, String field) {
    JsonNode value = node.get(field);
    if (value == null) {
      throw metadata.poison(DlqErrorCode.MISSING_REQUIRED_FIELD);
    }
    if (!value.isString() || value.asString().isBlank()) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
    return value.asString();
  }

  private static String requiredId(JsonNode node, Metadata metadata, String field) {
    String value = requiredText(node, metadata, field);
    if (!ID_PATTERN.matcher(value).matches()) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
    return value;
  }

  private static String requiredBoundedText(
      JsonNode node, Metadata metadata, String field, int maxLength) {
    String value = requiredText(node, metadata, field);
    if (value.length() > maxLength) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
    return value;
  }

  private static long requiredPositiveLong(JsonNode node, Metadata metadata, String field) {
    JsonNode value = node.get(field);
    if (value == null) {
      throw metadata.poison(DlqErrorCode.MISSING_REQUIRED_FIELD);
    }
    if (!value.isIntegralNumber() || value.asLong() < 1L) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
    return value.asLong();
  }

  private static Instant requiredInstant(JsonNode node, Metadata metadata, String field) {
    String value = requiredText(node, metadata, field);
    try {
      return Instant.parse(value);
    } catch (DateTimeParseException ex) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
  }

  private static SelectionStatus requiredStatus(JsonNode node, Metadata metadata, String field) {
    String value = requiredText(node, metadata, field);
    try {
      return SelectionStatus.valueOf(value);
    } catch (IllegalArgumentException ex) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
  }

  private static BigDecimal requiredOdds(JsonNode node, Metadata metadata, String field) {
    JsonNode value = node.get(field);
    if (value == null) {
      throw metadata.poison(DlqErrorCode.MISSING_REQUIRED_FIELD);
    }
    if (!value.isString() || !ODDS_PATTERN.matcher(value.asString()).matches()) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
    try {
      return new BigDecimal(value.asString());
    } catch (NumberFormatException ex) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
  }

  private static JsonNode requiredObject(JsonNode node, Metadata metadata, String field) {
    JsonNode value = node.get(field);
    if (value == null) {
      throw metadata.poison(DlqErrorCode.MISSING_REQUIRED_FIELD);
    }
    if (!value.isObject()) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
    return value;
  }

  private static UUID parseUuid(String value, Metadata metadata) {
    try {
      return UUID.fromString(value);
    } catch (IllegalArgumentException ex) {
      throw metadata.poison(DlqErrorCode.INVALID_EVENT_SCHEMA);
    }
  }

  private record Metadata(
      @Nullable UUID messageId, @Nullable Long sequenceNumber, @Nullable Integer schemaVersion) {

    static Metadata from(JsonNode root) {
      UUID messageId = null;
      JsonNode messageNode = root.get("messageId");
      if (messageNode != null && messageNode.isString()) {
        try {
          messageId = UUID.fromString(messageNode.asString());
        } catch (IllegalArgumentException ex) {
          messageId = null;
        }
      }
      Long sequence = null;
      JsonNode seqNode = root.get("sequenceNumber");
      if (seqNode != null && seqNode.isIntegralNumber()) {
        sequence = seqNode.asLong();
      }
      Integer schema = null;
      JsonNode schemaNode = root.get("schemaVersion");
      if (schemaNode != null && schemaNode.isIntegralNumber()) {
        schema = schemaNode.asInt();
      }
      return new Metadata(messageId, sequence, schema);
    }

    Metadata withMessageId(UUID value) {
      return new Metadata(value, sequenceNumber, schemaVersion);
    }

    Metadata withSequenceNumber(long value) {
      return new Metadata(messageId, value, schemaVersion);
    }

    FeedPoisonException poison(DlqErrorCode code) {
      return new FeedPoisonException(code, messageId, sequenceNumber, schemaVersion);
    }
  }
}
