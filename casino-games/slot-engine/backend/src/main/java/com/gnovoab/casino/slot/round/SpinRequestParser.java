package com.gnovoab.casino.slot.round;

import com.gnovoab.casino.slot.shared.ApiException;
import com.gnovoab.casino.slot.shared.FieldError;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;

/** Strict token-level parser for the closed {@code SpinRequest} body (AC-RND-4). */
public final class SpinRequestParser {

  private static final int MAX_BODY_BYTES = 4_096;
  private static final int MAX_DEPTH = 8;
  private static final JsonFactory FACTORY =
      JsonFactory.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .streamReadConstraints(
              StreamReadConstraints.builder()
                  .maxNestingDepth(MAX_DEPTH)
                  .maxStringLength(1_024)
                  .maxNumberLength(64)
                  .maxNameLength(128)
                  .build())
          .build();

  private SpinRequestParser() {}

  public static long parseCoinValueMinorUnits(@Nullable String rawBody) {
    if (rawBody == null || rawBody.isBlank()) {
      throw validation("Request body is required.");
    }
    byte[] bytes = rawBody.getBytes(StandardCharsets.UTF_8);
    if (bytes.length > MAX_BODY_BYTES) {
      throw validation("Request body is too large.");
    }
    try (JsonParser parser = FACTORY.createParser(bytes)) {
      JsonToken root = parser.nextToken();
      if (root != JsonToken.START_OBJECT) {
        throw validation("Request body must be a JSON object.");
      }
      Long coinValue = null;
      while (true) {
        JsonToken token = parser.nextToken();
        if (token == JsonToken.END_OBJECT) {
          break;
        }
        if (token == null) {
          throw validation("Malformed JSON request body.");
        }
        if (token != JsonToken.PROPERTY_NAME) {
          throw validation("Malformed JSON request body.");
        }
        String name = parser.currentName();
        if (!"coinValueMinorUnits".equals(name)) {
          throw validation(
              "Unknown request field: " + name + ".",
              List.of(new FieldError(name, "Unknown property.")));
        }
        if (coinValue != null) {
          throw validation(
              "Duplicate field: coinValueMinorUnits.",
              List.of(new FieldError("coinValueMinorUnits", "Duplicate property.")));
        }
        JsonToken valueToken = parser.nextToken();
        if (valueToken != JsonToken.VALUE_NUMBER_INT) {
          throw validation(
              "coinValueMinorUnits must be a positive integer.",
              List.of(new FieldError("coinValueMinorUnits", "Must be a positive integer.")));
        }
        try {
          coinValue = Long.parseLong(parser.getText());
        } catch (NumberFormatException ex) {
          throw validation(
              "coinValueMinorUnits is out of range.",
              List.of(new FieldError("coinValueMinorUnits", "Must be a positive integer.")));
        }
      }
      if (parser.nextToken() != null) {
        throw validation("Malformed JSON request body.");
      }
      if (coinValue == null) {
        throw validation(
            "coinValueMinorUnits is required.",
            List.of(new FieldError("coinValueMinorUnits", "Required.")));
      }
      if (coinValue <= 0L) {
        throw validation(
            "coinValueMinorUnits must be a positive integer.",
            List.of(new FieldError("coinValueMinorUnits", "Must be a positive integer.")));
      }
      return coinValue;
    } catch (JacksonException ex) {
      throw validation("Malformed JSON request body.");
    }
  }

  private static ApiException validation(String detail) {
    return ApiException.validation(detail, null);
  }

  private static ApiException validation(String detail, List<FieldError> fieldErrors) {
    return ApiException.validation(detail, fieldErrors);
  }
}
