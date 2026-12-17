package com.gnovoab.casino.slot.math.config;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Strict token-level JSON reader and canonical serializer. The reader walks Jackson tokens
 * directly, rejecting duplicate keys, malformed syntax, and (at schema access) every implicit
 * coercion instead of relying on post-parse casts. No lenient JSON feature is enabled.
 */
public final class StrictJson {

  private static final int MAX_DEPTH = 64;
  private static final long MAX_DOCUMENT_LENGTH = 4_000_000L;
  private static final int MAX_STRING_LENGTH = 100_000;
  private static final int MAX_NUMBER_LENGTH = 128;
  private static final int MAX_NAME_LENGTH = 1_024;

  private static final JsonMapper STRICT_MAPPER =
      JsonMapper.builder(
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
                          .maxNestingDepth(MAX_DEPTH)
                          .maxDocumentLength(MAX_DOCUMENT_LENGTH)
                          .maxStringLength(MAX_STRING_LENGTH)
                          .maxNumberLength(MAX_NUMBER_LENGTH)
                          .maxNameLength(MAX_NAME_LENGTH)
                          .build())
                  .build())
          .build();

  private StrictJson() {}

  /** Parses one complete strict JSON document, rejecting trailing content. */
  public static Value parse(byte[] bytes, String source) {
    try (JsonParser parser = STRICT_MAPPER.createParser(bytes)) {
      JsonToken token = parser.nextToken();
      if (token == null) {
        throw error(source, "$", "empty JSON document");
      }
      Value value = parseValue(parser, token, source, "$");
      if (parser.nextToken() != null) {
        throw error(source, "$", "unexpected trailing token after root value");
      }
      return value;
    } catch (JacksonException ex) {
      throw new MathValidationException(
          source, "$", "malformed JSON: " + ex.getOriginalMessage(), ex);
    }
  }

  private static Value parseValue(JsonParser parser, JsonToken token, String source, String path) {
    if (token == JsonToken.START_OBJECT) {
      return parseObject(parser, source, path);
    }
    if (token == JsonToken.START_ARRAY) {
      return parseArray(parser, source, path);
    }
    if (token == JsonToken.VALUE_STRING) {
      return new StringValue(parser.getText());
    }
    if (token == JsonToken.VALUE_NUMBER_INT) {
      String text = parser.getText();
      try {
        return new LongValue(Long.parseLong(text));
      } catch (NumberFormatException ex) {
        throw new MathValidationException(
            source, path, "integer literal out of signed 64-bit range: " + text, ex);
      }
    }
    if (token == JsonToken.VALUE_NUMBER_FLOAT) {
      return new DecimalValue(parser.getText());
    }
    if (token == JsonToken.VALUE_TRUE) {
      return new BooleanValue(true);
    }
    if (token == JsonToken.VALUE_FALSE) {
      return new BooleanValue(false);
    }
    if (token == JsonToken.VALUE_NULL) {
      return new NullValue();
    }
    throw error(source, path, "unexpected JSON token: " + token);
  }

  private static ObjectValue parseObject(JsonParser parser, String source, String path) {
    Map<String, Value> fields = new LinkedHashMap<>();
    while (true) {
      JsonToken token = parser.nextToken();
      if (token == JsonToken.END_OBJECT) {
        break;
      }
      if (token == null) {
        throw error(source, path, "unexpected end of input inside object");
      }
      if (token != JsonToken.PROPERTY_NAME) {
        throw error(source, path, "expected object property name");
      }
      String name = parser.currentName();
      String childPath = StrictSchema.childPath(path, name);
      if (fields.containsKey(name)) {
        throw error(source, childPath, "duplicate property '" + name + "'");
      }
      JsonToken valueToken = parser.nextToken();
      if (valueToken == null) {
        throw error(source, childPath, "unexpected end of input after property name");
      }
      fields.put(name, parseValue(parser, valueToken, source, childPath));
    }
    return new ObjectValue(fields);
  }

  private static ArrayValue parseArray(JsonParser parser, String source, String path) {
    List<Value> items = new ArrayList<>();
    while (true) {
      JsonToken token = parser.nextToken();
      if (token == JsonToken.END_ARRAY) {
        break;
      }
      if (token == null) {
        throw error(source, path, "unexpected end of input inside array");
      }
      String childPath = path + "[" + items.size() + "]";
      items.add(parseValue(parser, token, source, childPath));
    }
    return new ArrayValue(items);
  }

  private static MathValidationException error(String source, String field, String reason) {
    return new MathValidationException(source, field, reason);
  }

  /**
   * Canonical serialization (architecture §11.2): compact separators, object keys recursively
   * sorted, array order preserved, UTF-8 JSON string escaping without ASCII forcing.
   */
  public static String canonicalJson(Value value) {
    StringBuilder out = new StringBuilder();
    appendCanonical(out, value);
    return out.toString();
  }

  private static void appendCanonical(StringBuilder out, Value value) {
    if (value instanceof ObjectValue object) {
      out.append('{');
      Map<String, Value> sorted = new TreeMap<>(object.fields());
      boolean first = true;
      for (Map.Entry<String, Value> entry : sorted.entrySet()) {
        if (!first) {
          out.append(',');
        }
        first = false;
        appendString(out, entry.getKey());
        out.append(':');
        appendCanonical(out, entry.getValue());
      }
      out.append('}');
    } else if (value instanceof ArrayValue array) {
      out.append('[');
      boolean first = true;
      for (Value item : array.items()) {
        if (!first) {
          out.append(',');
        }
        first = false;
        appendCanonical(out, item);
      }
      out.append(']');
    } else if (value instanceof StringValue string) {
      appendString(out, string.value());
    } else if (value instanceof LongValue number) {
      out.append(number.value());
    } else if (value instanceof DecimalValue decimal) {
      out.append(decimal.text());
    } else if (value instanceof BooleanValue bool) {
      out.append(bool.value());
    } else {
      out.append("null");
    }
  }

  /** Appends a standards-compliant JSON string literal. */
  public static void appendString(StringBuilder out, String value) {
    out.append('"');
    for (int i = 0; i < value.length(); i++) {
      char ch = value.charAt(i);
      switch (ch) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\b' -> out.append("\\b");
        case '\f' -> out.append("\\f");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (ch < 0x20) {
            out.append("\\u");
            String hex = Integer.toHexString(ch);
            for (int pad = hex.length(); pad < 4; pad++) {
              out.append('0');
            }
            out.append(hex);
          } else {
            out.append(ch);
          }
        }
      }
    }
    out.append('"');
  }

  /** Lowercase hex SHA-256 of the canonical UTF-8 serialization. */
  public static String canonicalHash(Value value) {
    byte[] canonical = canonicalJson(value).getBytes(StandardCharsets.UTF_8);
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hashed = digest.digest(canonical);
      StringBuilder hex = new StringBuilder(hashed.length * 2);
      for (byte b : hashed) {
        hex.append(Character.forDigit((b >> 4) & 0xF, 16));
        hex.append(Character.forDigit(b & 0xF, 16));
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 unavailable", ex);
    }
  }

  /** Base strict JSON value node. */
  public sealed interface Value
      permits ObjectValue,
          ArrayValue,
          StringValue,
          LongValue,
          DecimalValue,
          BooleanValue,
          NullValue {}

  /** JSON object preserving source property order for canonical sorting. */
  public record ObjectValue(Map<String, Value> fields) implements Value {
    public ObjectValue {
      fields = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(fields));
    }
  }

  /** JSON array preserving array order. */
  public record ArrayValue(List<Value> items) implements Value {
    public ArrayValue {
      items = List.copyOf(items);
    }
  }

  /** JSON string token. */
  public record StringValue(String value) implements Value {}

  /** JSON integer token fitting signed 64-bit. */
  public record LongValue(long value) implements Value {}

  /** JSON floating-point/decimal token; rejected by integer schema accessors. */
  public record DecimalValue(String text) implements Value {}

  /** JSON boolean token. */
  public record BooleanValue(boolean value) implements Value {}

  /** JSON null token. */
  public record NullValue() implements Value {}
}
