package com.gnovoab.casino.slot.walletclient.http;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonReadFeature;

/**
 * Strict parser for ADR-006 internal wallet response bodies (transaction receipt and RFC 7807
 * ProblemDetail errorCode). Rejects bodies above 64KiB, duplicate keys, trailing content, lenient
 * JSON syntax, non-numeric decimals, and scale &gt; 2; any violation yields {@code null} so callers
 * fail closed without rounding.
 */
final class WalletJson {

  private static final int MAX_BODY_BYTES = 65_536;
  private static final JsonFactory FACTORY =
      JsonFactory.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .disable(
              JsonReadFeature.ALLOW_JAVA_COMMENTS,
              JsonReadFeature.ALLOW_YAML_COMMENTS,
              JsonReadFeature.ALLOW_BACKSLASH_ESCAPING_ANY_CHARACTER,
              JsonReadFeature.ALLOW_SINGLE_QUOTES,
              JsonReadFeature.ALLOW_RS_CONTROL_CHAR,
              JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS,
              JsonReadFeature.ALLOW_UNQUOTED_PROPERTY_NAMES,
              JsonReadFeature.ALLOW_LEADING_DECIMAL_POINT_FOR_NUMBERS,
              JsonReadFeature.ALLOW_LEADING_PLUS_SIGN_FOR_NUMBERS,
              JsonReadFeature.ALLOW_LEADING_ZEROS_FOR_NUMBERS,
              JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS,
              JsonReadFeature.ALLOW_TRAILING_DECIMAL_POINT_FOR_NUMBERS,
              JsonReadFeature.ALLOW_MISSING_VALUES,
              JsonReadFeature.ALLOW_TRAILING_COMMA)
          .streamReadConstraints(
              StreamReadConstraints.builder()
                  .maxNestingDepth(10)
                  .maxStringLength(2_048)
                  .maxNumberLength(64)
                  .maxNameLength(256)
                  .build())
          .build();

  private WalletJson() {}

  record Receipt(
      String type,
      long amountMinorUnits,
      long balanceAfterMinorUnits,
      String gameId,
      String externalReferenceId) {}

  static @Nullable Receipt parseReceipt(byte[] bytes) {
    if (bytes.length == 0 || bytes.length > MAX_BODY_BYTES) {
      return null;
    }
    try (JsonParser parser = FACTORY.createParser(bytes)) {
      if (parser.nextToken() != JsonToken.START_OBJECT) {
        return null;
      }
      String type = null;
      Long amountMinor = null;
      Long balanceAfterMinor = null;
      String gameId = null;
      String externalReferenceId = null;
      while (true) {
        JsonToken token = parser.nextToken();
        if (token == JsonToken.END_OBJECT) {
          break;
        }
        if (token != JsonToken.PROPERTY_NAME) {
          return null;
        }
        String name = parser.currentName();
        JsonToken valueToken = parser.nextToken();
        switch (name) {
          case "type" -> type = readString(parser, valueToken);
          case "amount" -> amountMinor = readMinor(parser, valueToken);
          case "balanceAfter" -> balanceAfterMinor = readMinor(parser, valueToken);
          case "gameId" -> gameId = readString(parser, valueToken);
          case "externalReferenceId" -> externalReferenceId = readString(parser, valueToken);
          default -> skipValue(parser, valueToken);
        }
      }
      if (parser.nextToken() != null) {
        return null;
      }
      if (type == null
          || amountMinor == null
          || balanceAfterMinor == null
          || gameId == null
          || externalReferenceId == null) {
        return null;
      }
      return new Receipt(type, amountMinor, balanceAfterMinor, gameId, externalReferenceId);
    } catch (RuntimeException ex) {
      return null;
    }
  }

  static @Nullable String parseErrorCode(byte[] bytes) {
    if (bytes.length == 0 || bytes.length > MAX_BODY_BYTES) {
      return null;
    }
    try (JsonParser parser = FACTORY.createParser(bytes)) {
      if (parser.nextToken() != JsonToken.START_OBJECT) {
        return null;
      }
      String errorCode = null;
      while (true) {
        JsonToken token = parser.nextToken();
        if (token == JsonToken.END_OBJECT) {
          break;
        }
        if (token != JsonToken.PROPERTY_NAME) {
          return null;
        }
        String name = parser.currentName();
        JsonToken valueToken = parser.nextToken();
        if ("errorCode".equals(name)) {
          errorCode = readString(parser, valueToken);
          if (errorCode == null) {
            return null;
          }
        } else {
          skipValue(parser, valueToken);
        }
      }
      if (parser.nextToken() != null) {
        return null;
      }
      return errorCode;
    } catch (RuntimeException ex) {
      return null;
    }
  }

  private static @Nullable String readString(JsonParser parser, JsonToken token)
      throws JacksonException {
    if (token != JsonToken.VALUE_STRING) {
      return null;
    }
    String value = parser.getText();
    return value == null || value.isBlank() ? null : value;
  }

  private static @Nullable Long readMinor(JsonParser parser, JsonToken token)
      throws JacksonException {
    if (token != JsonToken.VALUE_NUMBER_INT && token != JsonToken.VALUE_NUMBER_FLOAT) {
      return null;
    }
    String text = parser.getText();
    if (text == null || text.isEmpty()) {
      return null;
    }
    if (text.indexOf('e') >= 0 || text.indexOf('E') >= 0) {
      return null;
    }
    BigDecimal decimal;
    try {
      decimal = new BigDecimal(text);
    } catch (NumberFormatException ex) {
      return null;
    }
    return toMinorUnits(decimal);
  }

  static @Nullable Long toMinorUnits(BigDecimal decimal) {
    if (decimal.signum() < 0 || decimal.scale() < 0 || decimal.scale() > 2) {
      return null;
    }
    try {
      return decimal.movePointRight(2).longValueExact();
    } catch (ArithmeticException ex) {
      return null;
    }
  }

  private static void skipValue(JsonParser parser, JsonToken token) throws JacksonException {
    if (token == null) {
      throw new IllegalArgumentException("unexpected end of JSON");
    }
    if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
      parser.skipChildren();
    }
  }
}
