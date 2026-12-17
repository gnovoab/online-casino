package com.gnovoab.casino.slot.math.config;

import com.gnovoab.casino.slot.math.kernel.Board;
import com.gnovoab.casino.slot.math.kernel.EvaluationRules;
import com.gnovoab.casino.slot.math.kernel.MathPack;
import com.gnovoab.casino.slot.math.kernel.PaylineDef;
import com.gnovoab.casino.slot.math.kernel.PaytableEntry;
import com.gnovoab.casino.slot.math.kernel.PaytableScope;
import com.gnovoab.casino.slot.math.kernel.Provenance;
import com.gnovoab.casino.slot.math.kernel.ReelSet;
import com.gnovoab.casino.slot.math.kernel.SlotFeature;
import com.gnovoab.casino.slot.math.kernel.SymbolDef;
import com.gnovoab.casino.slot.math.kernel.SymbolRole;
import com.gnovoab.casino.slot.math.kernel.WeightedEntry;
import com.gnovoab.casino.slot.math.kernel.WeightedTable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Strict loader for immutable versioned Math Pack artifacts. */
public final class MathPackLoader {

  private static final Set<String> ROOT_FIELDS =
      Set.of(
          "schemaVersion",
          "mathModelId",
          "version",
          "mechanicType",
          "targetRtpBps",
          "provenance",
          "board",
          "symbols",
          "evaluation",
          "paytable",
          "reelSets",
          "weightedTables",
          "features",
          "maxFeatureSpins",
          "maxRespins",
          "maxStepsPerRound",
          "maxWinCapInCredits");
  private static final Set<String> PROVENANCE_FIELDS =
      Set.of("referenceUrls", "license", "originality");
  private static final Set<String> BOARD_FIELDS = Set.of("defaultReelHeights");
  private static final Set<String> SYMBOL_FIELDS = Set.of("id", "label", "role");
  private static final Set<String> EVALUATION_FIELDS = Set.of("mode", "costInCredits", "paylines");
  private static final Set<String> PAYLINE_FIELDS = Set.of("id", "rows");
  private static final Set<String> PAYTABLE_FIELDS =
      Set.of("symbolId", "matchCount", "scope", "payInCredits");
  private static final Set<String> REEL_SET_FIELDS = Set.of("reelSetId", "mode", "reels");
  private static final Set<String> WEIGHTED_TABLE_FIELDS = Set.of("tableId", "entries");
  private static final Set<String> WEIGHTED_ENTRY_FIELDS = Set.of("symbolId", "weight");
  private static final Set<String> FEATURE_FIELDS = Set.of("type");

  private MathPackLoader() {}

  public static LoadedMathPack load(Path path) {
    try {
      return parse(Files.readAllBytes(path), path.toString());
    } catch (IOException ex) {
      throw new MathValidationException(
          path.toString(), "$", "unable to read file: " + ex.getMessage(), ex);
    }
  }

  public static LoadedMathPack parse(byte[] bytes, String sourceName) {
    StrictJson.Value root = StrictJson.parse(bytes, sourceName);
    StrictJson.ObjectValue object = StrictSchema.object(root, sourceName, "$", "Math Pack");
    StrictSchema.rejectUnknown(object, sourceName, "$", ROOT_FIELDS, "Math Pack");
    Map<String, StrictJson.Value> fields = object.fields();

    int schemaVersion =
        StrictSchema.intValue(
            StrictSchema.requireField(object, fields, sourceName, "$", "schemaVersion"),
            sourceName,
            "$.schemaVersion",
            "schemaVersion");
    String mathModelId =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, sourceName, "$", "mathModelId"),
            sourceName,
            "$.mathModelId",
            "mathModelId");
    String version =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, sourceName, "$", "version"),
            sourceName,
            "$.version",
            "version");
    String mechanicType =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, sourceName, "$", "mechanicType"),
            sourceName,
            "$.mechanicType",
            "mechanicType");
    int targetRtpBps =
        StrictSchema.intValue(
            StrictSchema.requireField(object, fields, sourceName, "$", "targetRtpBps"),
            sourceName,
            "$.targetRtpBps",
            "targetRtpBps");

    Provenance provenance =
        parseProvenance(
            StrictSchema.requireField(object, fields, sourceName, "$", "provenance"), sourceName);
    Board board =
        parseBoard(StrictSchema.requireField(object, fields, sourceName, "$", "board"), sourceName);
    List<SymbolDef> symbols =
        parseSymbols(
            StrictSchema.requireField(object, fields, sourceName, "$", "symbols"), sourceName);
    EvaluationRules evaluation =
        parseEvaluation(
            StrictSchema.requireField(object, fields, sourceName, "$", "evaluation"), sourceName);
    List<PaytableEntry> paytable =
        parsePaytable(
            StrictSchema.requireField(object, fields, sourceName, "$", "paytable"), sourceName);
    List<ReelSet> reelSets =
        parseReelSets(
            StrictSchema.requireField(object, fields, sourceName, "$", "reelSets"), sourceName);
    List<WeightedTable> weightedTables =
        fields.containsKey("weightedTables")
            ? parseWeightedTables(
                StrictSchema.requireField(object, fields, sourceName, "$", "weightedTables"),
                sourceName)
            : List.of();
    List<SlotFeature> features =
        parseFeatures(
            StrictSchema.requireField(object, fields, sourceName, "$", "features"), sourceName);
    long maxFeatureSpins =
        StrictSchema.longValue(
            StrictSchema.requireField(object, fields, sourceName, "$", "maxFeatureSpins"),
            sourceName,
            "$.maxFeatureSpins",
            "maxFeatureSpins");
    long maxRespins =
        StrictSchema.longValue(
            StrictSchema.requireField(object, fields, sourceName, "$", "maxRespins"),
            sourceName,
            "$.maxRespins",
            "maxRespins");
    long maxStepsPerRound =
        StrictSchema.longValue(
            StrictSchema.requireField(object, fields, sourceName, "$", "maxStepsPerRound"),
            sourceName,
            "$.maxStepsPerRound",
            "maxStepsPerRound");
    long maxWinCapInCredits =
        StrictSchema.longValue(
            StrictSchema.requireField(object, fields, sourceName, "$", "maxWinCapInCredits"),
            sourceName,
            "$.maxWinCapInCredits",
            "maxWinCapInCredits");

    MathPack pack =
        new MathPack(
            schemaVersion,
            mathModelId,
            version,
            mechanicType,
            targetRtpBps,
            provenance,
            board,
            symbols,
            evaluation,
            paytable,
            reelSets,
            weightedTables,
            features,
            maxFeatureSpins,
            maxRespins,
            maxStepsPerRound,
            maxWinCapInCredits);
    String canonicalJson = StrictJson.canonicalJson(root);
    String hash = StrictJson.canonicalHash(root);
    return new LoadedMathPack(pack, hash, canonicalJson, sourceName);
  }

  private static Provenance parseProvenance(StrictJson.Value value, String source) {
    StrictJson.ObjectValue object =
        StrictSchema.object(value, source, "$.provenance", "provenance");
    StrictSchema.rejectUnknown(object, source, "$.provenance", PROVENANCE_FIELDS, "provenance");
    Map<String, StrictJson.Value> fields = object.fields();
    StrictJson.ArrayValue urls =
        StrictSchema.array(
            StrictSchema.requireField(object, fields, source, "$.provenance", "referenceUrls"),
            source,
            "$.provenance.referenceUrls",
            "referenceUrls");
    List<String> referenceUrls = new ArrayList<>(urls.items().size());
    for (int i = 0; i < urls.items().size(); i++) {
      referenceUrls.add(
          StrictSchema.string(
              urls.items().get(i),
              source,
              "$.provenance.referenceUrls[" + i + "]",
              "referenceUrls[i]"));
    }
    String license =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, source, "$.provenance", "license"),
            source,
            "$.provenance.license",
            "license");
    String originality =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, source, "$.provenance", "originality"),
            source,
            "$.provenance.originality",
            "originality");
    return new Provenance(referenceUrls, license, originality);
  }

  private static Board parseBoard(StrictJson.Value value, String source) {
    StrictJson.ObjectValue object = StrictSchema.object(value, source, "$.board", "board");
    StrictSchema.rejectUnknown(object, source, "$.board", BOARD_FIELDS, "board");
    Map<String, StrictJson.Value> fields = object.fields();
    StrictJson.ArrayValue heights =
        StrictSchema.array(
            StrictSchema.requireField(object, fields, source, "$.board", "defaultReelHeights"),
            source,
            "$.board.defaultReelHeights",
            "defaultReelHeights");
    List<Integer> parsed = new ArrayList<>(heights.items().size());
    for (int i = 0; i < heights.items().size(); i++) {
      parsed.add(
          StrictSchema.intValue(
              heights.items().get(i),
              source,
              "$.board.defaultReelHeights[" + i + "]",
              "defaultReelHeights[i]"));
    }
    return new Board(parsed);
  }

  private static List<SymbolDef> parseSymbols(StrictJson.Value value, String source) {
    StrictJson.ArrayValue array = StrictSchema.array(value, source, "$.symbols", "symbols");
    List<SymbolDef> symbols = new ArrayList<>(array.items().size());
    for (int i = 0; i < array.items().size(); i++) {
      String path = "$.symbols[" + i + "]";
      StrictJson.ObjectValue object =
          StrictSchema.object(array.items().get(i), source, path, "symbol");
      StrictSchema.rejectUnknown(object, source, path, SYMBOL_FIELDS, "symbol");
      Map<String, StrictJson.Value> fields = object.fields();
      String id =
          StrictSchema.string(
              StrictSchema.requireField(object, fields, source, path, "id"),
              source,
              path + ".id",
              "symbol id");
      String label =
          StrictSchema.string(
              StrictSchema.requireField(object, fields, source, path, "label"),
              source,
              path + ".label",
              "symbol label");
      String roleText =
          StrictSchema.string(
              StrictSchema.requireField(object, fields, source, path, "role"),
              source,
              path + ".role",
              "symbol role");
      SymbolRole role;
      try {
        role = SymbolRole.valueOf(roleText);
      } catch (IllegalArgumentException ex) {
        throw new MathValidationException(
            source, path + ".role", "unknown symbol role '" + roleText + "'", ex);
      }
      symbols.add(new SymbolDef(id, label, role));
    }
    return symbols;
  }

  private static EvaluationRules parseEvaluation(StrictJson.Value value, String source) {
    StrictJson.ObjectValue object =
        StrictSchema.object(value, source, "$.evaluation", "evaluation");
    StrictSchema.rejectUnknown(object, source, "$.evaluation", EVALUATION_FIELDS, "evaluation");
    Map<String, StrictJson.Value> fields = object.fields();
    String mode =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, source, "$.evaluation", "mode"),
            source,
            "$.evaluation.mode",
            "mode");
    long costInCredits =
        StrictSchema.longValue(
            StrictSchema.requireField(object, fields, source, "$.evaluation", "costInCredits"),
            source,
            "$.evaluation.costInCredits",
            "costInCredits");
    StrictJson.ArrayValue paylinesArray =
        StrictSchema.array(
            StrictSchema.requireField(object, fields, source, "$.evaluation", "paylines"),
            source,
            "$.evaluation.paylines",
            "paylines");
    List<PaylineDef> paylines = new ArrayList<>(paylinesArray.items().size());
    for (int i = 0; i < paylinesArray.items().size(); i++) {
      String path = "$.evaluation.paylines[" + i + "]";
      StrictJson.ObjectValue line =
          StrictSchema.object(paylinesArray.items().get(i), source, path, "payline");
      StrictSchema.rejectUnknown(line, source, path, PAYLINE_FIELDS, "payline");
      Map<String, StrictJson.Value> lineFields = line.fields();
      String id =
          StrictSchema.string(
              StrictSchema.requireField(line, lineFields, source, path, "id"),
              source,
              path + ".id",
              "payline id");
      StrictJson.ArrayValue rowsArray =
          StrictSchema.array(
              StrictSchema.requireField(line, lineFields, source, path, "rows"),
              source,
              path + ".rows",
              "payline rows");
      List<Integer> rows = new ArrayList<>(rowsArray.items().size());
      for (int r = 0; r < rowsArray.items().size(); r++) {
        rows.add(
            StrictSchema.intValue(
                rowsArray.items().get(r), source, path + ".rows[" + r + "]", "payline row"));
      }
      paylines.add(new PaylineDef(id, rows));
    }
    return new EvaluationRules(mode, costInCredits, paylines);
  }

  private static List<PaytableEntry> parsePaytable(StrictJson.Value value, String source) {
    StrictJson.ArrayValue array = StrictSchema.array(value, source, "$.paytable", "paytable");
    List<PaytableEntry> entries = new ArrayList<>(array.items().size());
    for (int i = 0; i < array.items().size(); i++) {
      String path = "$.paytable[" + i + "]";
      StrictJson.ObjectValue object =
          StrictSchema.object(array.items().get(i), source, path, "paytable entry");
      StrictSchema.rejectUnknown(object, source, path, PAYTABLE_FIELDS, "paytable entry");
      Map<String, StrictJson.Value> fields = object.fields();
      String symbolId =
          StrictSchema.string(
              StrictSchema.requireField(object, fields, source, path, "symbolId"),
              source,
              path + ".symbolId",
              "symbolId");
      int matchCount =
          StrictSchema.intValue(
              StrictSchema.requireField(object, fields, source, path, "matchCount"),
              source,
              path + ".matchCount",
              "matchCount");
      PaytableScope scope = PaytableScope.PAYLINE;
      if (fields.containsKey("scope")) {
        String scopeText =
            StrictSchema.string(
                StrictSchema.requireField(object, fields, source, path, "scope"),
                source,
                path + ".scope",
                "scope");
        try {
          scope = PaytableScope.valueOf(scopeText);
        } catch (IllegalArgumentException ex) {
          throw new MathValidationException(
              source, path + ".scope", "unknown paytable scope '" + scopeText + "'", ex);
        }
      }
      long payInCredits =
          StrictSchema.longValue(
              StrictSchema.requireField(object, fields, source, path, "payInCredits"),
              source,
              path + ".payInCredits",
              "payInCredits");
      entries.add(new PaytableEntry(symbolId, matchCount, scope, payInCredits));
    }
    return entries;
  }

  private static List<ReelSet> parseReelSets(StrictJson.Value value, String source) {
    StrictJson.ArrayValue array = StrictSchema.array(value, source, "$.reelSets", "reelSets");
    List<ReelSet> sets = new ArrayList<>(array.items().size());
    for (int i = 0; i < array.items().size(); i++) {
      String path = "$.reelSets[" + i + "]";
      StrictJson.ObjectValue object =
          StrictSchema.object(array.items().get(i), source, path, "reel set");
      StrictSchema.rejectUnknown(object, source, path, REEL_SET_FIELDS, "reel set");
      Map<String, StrictJson.Value> fields = object.fields();
      String reelSetId =
          StrictSchema.string(
              StrictSchema.requireField(object, fields, source, path, "reelSetId"),
              source,
              path + ".reelSetId",
              "reelSetId");
      String mode =
          StrictSchema.string(
              StrictSchema.requireField(object, fields, source, path, "mode"),
              source,
              path + ".mode",
              "reel set mode");
      StrictJson.ArrayValue reelsArray =
          StrictSchema.array(
              StrictSchema.requireField(object, fields, source, path, "reels"),
              source,
              path + ".reels",
              "reels");
      List<List<String>> reels = new ArrayList<>(reelsArray.items().size());
      for (int r = 0; r < reelsArray.items().size(); r++) {
        String reelPath = path + ".reels[" + r + "]";
        StrictJson.ArrayValue strip =
            StrictSchema.array(reelsArray.items().get(r), source, reelPath, "reel strip");
        List<String> symbols = new ArrayList<>(strip.items().size());
        for (int s = 0; s < strip.items().size(); s++) {
          symbols.add(
              StrictSchema.string(
                  strip.items().get(s), source, reelPath + "[" + s + "]", "reel symbol"));
        }
        reels.add(symbols);
      }
      sets.add(new ReelSet(reelSetId, mode, reels));
    }
    return sets;
  }

  private static List<WeightedTable> parseWeightedTables(StrictJson.Value value, String source) {
    StrictJson.ArrayValue array =
        StrictSchema.array(value, source, "$.weightedTables", "weightedTables");
    List<WeightedTable> tables = new ArrayList<>(array.items().size());
    for (int i = 0; i < array.items().size(); i++) {
      String path = "$.weightedTables[" + i + "]";
      StrictJson.ObjectValue object =
          StrictSchema.object(array.items().get(i), source, path, "weighted table");
      StrictSchema.rejectUnknown(object, source, path, WEIGHTED_TABLE_FIELDS, "weighted table");
      Map<String, StrictJson.Value> fields = object.fields();
      String tableId =
          StrictSchema.string(
              StrictSchema.requireField(object, fields, source, path, "tableId"),
              source,
              path + ".tableId",
              "tableId");
      StrictJson.ArrayValue entriesArray =
          StrictSchema.array(
              StrictSchema.requireField(object, fields, source, path, "entries"),
              source,
              path + ".entries",
              "entries");
      List<WeightedEntry> entries = new ArrayList<>(entriesArray.items().size());
      for (int e = 0; e < entriesArray.items().size(); e++) {
        String entryPath = path + ".entries[" + e + "]";
        StrictJson.ObjectValue entry =
            StrictSchema.object(entriesArray.items().get(e), source, entryPath, "weighted entry");
        StrictSchema.rejectUnknown(
            entry, source, entryPath, WEIGHTED_ENTRY_FIELDS, "weighted entry");
        Map<String, StrictJson.Value> entryFields = entry.fields();
        String symbolId =
            StrictSchema.string(
                StrictSchema.requireField(entry, entryFields, source, entryPath, "symbolId"),
                source,
                entryPath + ".symbolId",
                "symbolId");
        long weight =
            StrictSchema.longValue(
                StrictSchema.requireField(entry, entryFields, source, entryPath, "weight"),
                source,
                entryPath + ".weight",
                "weight");
        entries.add(new WeightedEntry(symbolId, weight));
      }
      tables.add(new WeightedTable(tableId, entries));
    }
    return tables;
  }

  private static List<SlotFeature> parseFeatures(StrictJson.Value value, String source) {
    StrictJson.ArrayValue array = StrictSchema.array(value, source, "$.features", "features");
    List<SlotFeature> features = new ArrayList<>();
    for (int i = 0; i < array.items().size(); i++) {
      String path = "$.features[" + i + "]";
      StrictJson.ObjectValue object =
          StrictSchema.object(array.items().get(i), source, path, "feature");
      StrictSchema.rejectUnknown(object, source, path, FEATURE_FIELDS, "feature");
      Map<String, StrictJson.Value> fields = object.fields();
      String type =
          StrictSchema.string(
              StrictSchema.requireField(object, fields, source, path, "type"),
              source,
              path + ".type",
              "feature type");
      throw new MathValidationException(
          source, path + ".type", "unsupported feature type '" + type + "'");
    }
    return features;
  }
}
