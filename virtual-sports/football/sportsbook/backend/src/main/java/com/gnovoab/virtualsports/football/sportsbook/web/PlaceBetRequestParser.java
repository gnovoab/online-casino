package com.gnovoab.virtualsports.football.sportsbook.web;

import com.gnovoab.virtualsports.football.sportsbook.bet.PlaceBetRequest;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException.FieldError;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Decimal-aware strict parser for PlaceBetRequest: rejects unknown/placeholder/multi-selection
 * fields, validates stake scale/bounds with exact BigDecimal arithmetic (never binary float), and
 * returns leak-free field errors.
 */
@Component
public class PlaceBetRequestParser {

  private static final Set<String> ALLOWED_FIELDS =
      Set.of("seriesId", "marketId", "selectionCode", "stake", "expectedOdds", "oddsVersion");
  private static final Pattern ID_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$");
  private static final Pattern ODDS_PATTERN =
      Pattern.compile("^(?:[1-9][0-9]*)(?:\\.[0-9]{1,4})?$");
  private static final BigDecimal MIN_STAKE = new BigDecimal("0.01");
  private static final BigDecimal MAX_STAKE = new BigDecimal("10000.00");

  private final JsonMapper strictMapper;

  public PlaceBetRequestParser() {
    JsonFactory factory =
        JsonFactory.builder()
            .streamReadConstraints(
                StreamReadConstraints.builder()
                    .maxNestingDepth(20)
                    .maxStringLength(2048)
                    .maxNameLength(128)
                    .maxDocumentLength(16384)
                    .build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();
    this.strictMapper =
        JsonMapper.builder(factory)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();
  }

  public PlaceBetRequest parse(byte[] body) {
    if (body == null || body.length == 0) {
      throw validation(List.of(new FieldError("body", "must not be empty")));
    }
    JsonNode root;
    try {
      root = strictMapper.readTree(body);
    } catch (JacksonException ex) {
      throw validation(List.of(new FieldError("body", "must be a valid JSON object")));
    }
    if (root == null || !root.isObject()) {
      throw validation(List.of(new FieldError("body", "must be a JSON object")));
    }
    List<FieldError> errors = new ArrayList<>();
    for (String name : root.propertyNames()) {
      if (!ALLOWED_FIELDS.contains(name)) {
        errors.add(new FieldError(name, "is not an allowed field"));
      }
    }
    String seriesId = requireId(root, "seriesId", errors);
    String marketId = requireId(root, "marketId", errors);
    String selectionCode = requireId(root, "selectionCode", errors);
    BigDecimal stake = parseStake(root, errors);
    BigDecimal expectedOdds = parseExpectedOdds(root, errors);
    Long oddsVersion = parseOddsVersion(root, errors);
    if (!errors.isEmpty()
        || seriesId == null
        || marketId == null
        || selectionCode == null
        || stake == null
        || expectedOdds == null
        || oddsVersion == null) {
      throw validation(errors);
    }
    return new PlaceBetRequest(seriesId, marketId, selectionCode, stake, expectedOdds, oddsVersion);
  }

  private static @Nullable String requireId(JsonNode root, String field, List<FieldError> errors) {
    JsonNode node = root.get(field);
    if (node == null) {
      errors.add(new FieldError(field, "must not be blank"));
      return null;
    }
    if (!node.isString()) {
      errors.add(new FieldError(field, "has invalid format"));
      return null;
    }
    String value = node.asString();
    if (!ID_PATTERN.matcher(value).matches()) {
      errors.add(new FieldError(field, "has invalid format"));
      return null;
    }
    return value;
  }

  private static @Nullable BigDecimal parseStake(JsonNode root, List<FieldError> errors) {
    JsonNode node = root.get("stake");
    if (node == null) {
      errors.add(new FieldError("stake", "must not be null"));
      return null;
    }
    if (!node.isNumber()) {
      errors.add(new FieldError("stake", "must be a decimal number"));
      return null;
    }
    BigDecimal stake;
    try {
      stake = node.decimalValue();
    } catch (RuntimeException ex) {
      errors.add(new FieldError("stake", "must be a decimal number"));
      return null;
    }
    if (stake.stripTrailingZeros().scale() > 2) {
      errors.add(new FieldError("stake", "must have at most 2 decimal places"));
      return null;
    }
    if (stake.compareTo(MIN_STAKE) < 0) {
      errors.add(new FieldError("stake", "must be greater than or equal to 0.01"));
      return null;
    }
    if (stake.compareTo(MAX_STAKE) > 0) {
      errors.add(new FieldError("stake", "must be less than or equal to 10000.00"));
      return null;
    }
    return stake.setScale(2, java.math.RoundingMode.UNNECESSARY);
  }

  private static @Nullable BigDecimal parseExpectedOdds(JsonNode root, List<FieldError> errors) {
    JsonNode node = root.get("expectedOdds");
    if (node == null) {
      errors.add(new FieldError("expectedOdds", "must not be null"));
      return null;
    }
    if (!node.isString() || !ODDS_PATTERN.matcher(node.asString()).matches()) {
      errors.add(new FieldError("expectedOdds", "has invalid format"));
      return null;
    }
    try {
      return new BigDecimal(node.asString());
    } catch (NumberFormatException ex) {
      errors.add(new FieldError("expectedOdds", "has invalid format"));
      return null;
    }
  }

  private static @Nullable Long parseOddsVersion(JsonNode root, List<FieldError> errors) {
    JsonNode node = root.get("oddsVersion");
    if (node == null) {
      errors.add(new FieldError("oddsVersion", "must not be null"));
      return null;
    }
    if (!node.isIntegralNumber() || node.asLong() < 1L) {
      errors.add(new FieldError("oddsVersion", "must be a positive integer"));
      return null;
    }
    return node.asLong();
  }

  private static SportsbookApiException validation(List<FieldError> errors) {
    return new SportsbookApiException(
        com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode.VALIDATION_ERROR,
        "Request validation failed.",
        errors);
  }
}
