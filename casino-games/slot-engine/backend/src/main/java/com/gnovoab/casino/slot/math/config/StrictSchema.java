package com.gnovoab.casino.slot.math.config;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Typed schema access helpers over {@link StrictJson} values with path-qualified errors. */
final class StrictSchema {

  private StrictSchema() {}

  static String childPath(String parent, String key) {
    return parent.equals("$") ? "$." + key : parent + "." + key;
  }

  static String indexPath(String parent, int index) {
    return parent + "[" + index + "]";
  }

  static MathValidationException error(String source, String field, String reason) {
    return new MathValidationException(source, field, reason);
  }

  static String typeName(StrictJson.Value value) {
    if (value instanceof StrictJson.ObjectValue) {
      return "object";
    }
    if (value instanceof StrictJson.ArrayValue) {
      return "array";
    }
    if (value instanceof StrictJson.StringValue) {
      return "string";
    }
    if (value instanceof StrictJson.LongValue || value instanceof StrictJson.DecimalValue) {
      return "number";
    }
    if (value instanceof StrictJson.BooleanValue) {
      return "boolean";
    }
    return "null";
  }

  static StrictJson.ObjectValue object(
      StrictJson.Value value, String source, String path, String label) {
    if (value instanceof StrictJson.ObjectValue object) {
      return object;
    }
    throw error(source, path, label + " must be a JSON object, found " + typeName(value));
  }

  static StrictJson.ArrayValue array(
      StrictJson.Value value, String source, String path, String label) {
    if (value instanceof StrictJson.ArrayValue array) {
      return array;
    }
    throw error(source, path, label + " must be a JSON array, found " + typeName(value));
  }

  static String string(StrictJson.Value value, String source, String path, String label) {
    if (value instanceof StrictJson.StringValue string) {
      return string.value();
    }
    throw error(source, path, label + " must be a JSON string, found " + typeName(value));
  }

  static long longValue(StrictJson.Value value, String source, String path, String label) {
    if (value instanceof StrictJson.LongValue number) {
      return number.value();
    }
    if (value instanceof StrictJson.DecimalValue) {
      throw error(source, path, label + " must be an integer (floating-point values are rejected)");
    }
    throw error(source, path, label + " must be an integer, found " + typeName(value));
  }

  static int intValue(StrictJson.Value value, String source, String path, String label) {
    long parsed = longValue(value, source, path, label);
    if (parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
      throw error(source, path, label + " is outside 32-bit integer range: " + parsed);
    }
    return (int) parsed;
  }

  static boolean booleanValue(StrictJson.Value value, String source, String path, String label) {
    if (value instanceof StrictJson.BooleanValue bool) {
      return bool.value();
    }
    throw error(source, path, label + " must be a JSON boolean, found " + typeName(value));
  }

  static double decimalValue(StrictJson.Value value, String source, String path, String label) {
    if (value instanceof StrictJson.LongValue number) {
      return (double) number.value();
    }
    if (value instanceof StrictJson.DecimalValue decimal) {
      double parsed;
      try {
        parsed = Double.parseDouble(decimal.text());
      } catch (NumberFormatException ex) {
        throw new MathValidationException(
            source, path, label + " is not a finite number: " + decimal.text(), ex);
      }
      if (!Double.isFinite(parsed)) {
        throw error(source, path, label + " must be a finite number");
      }
      return parsed;
    }
    throw error(source, path, label + " must be a number, found " + typeName(value));
  }

  static void rejectUnknown(
      StrictJson.ObjectValue object,
      String source,
      String path,
      Set<String> allowed,
      String label) {
    for (String key : object.fields().keySet()) {
      if (!allowed.contains(key)) {
        throw error(
            source,
            childPath(path, key),
            "unknown property '" + key + "' in " + label + " (allowed: " + allowed + ")");
      }
    }
  }

  static StrictJson.Value requireField(
      StrictJson.ObjectValue object,
      Map<String, StrictJson.Value> fields,
      String source,
      String path,
      String key) {
    if (!fields.containsKey(key)) {
      throw error(source, childPath(path, key), "missing required property '" + key + "'");
    }
    return fields.get(key);
  }

  static List<StrictJson.Value> items(
      StrictJson.Value value, String source, String path, String label) {
    return array(value, source, path, label).items();
  }
}
