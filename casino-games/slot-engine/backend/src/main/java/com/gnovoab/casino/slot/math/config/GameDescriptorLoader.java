package com.gnovoab.casino.slot.math.config;

import com.gnovoab.casino.slot.math.kernel.BettingConfig;
import com.gnovoab.casino.slot.math.kernel.GameDescriptor;
import com.gnovoab.casino.slot.math.kernel.MathModelRef;
import com.gnovoab.casino.slot.math.kernel.PresentationConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Strict loader for Game Descriptor artifacts ({@code slots/games/<gameId>.json}). */
public final class GameDescriptorLoader {

  private static final Set<String> ROOT_FIELDS =
      Set.of("gameId", "displayName", "description", "mathModelRef", "betting", "presentation");
  private static final Set<String> REF_FIELDS = Set.of("mathModelId", "activeVersion");
  private static final Set<String> BETTING_FIELDS =
      Set.of("coinValuesMinorUnits", "defaultCoinValueMinorUnits", "maxWinMultiplier");
  private static final Set<String> PRESENTATION_FIELDS = Set.of("themeKey", "stripPreviewPadding");

  private GameDescriptorLoader() {}

  public static GameDescriptor load(Path path) {
    try {
      return parse(Files.readAllBytes(path), path.toString());
    } catch (IOException ex) {
      throw new MathValidationException(
          path.toString(), "$", "unable to read file: " + ex.getMessage(), ex);
    }
  }

  public static GameDescriptor parse(byte[] bytes, String sourceName) {
    StrictJson.Value root = StrictJson.parse(bytes, sourceName);
    StrictJson.ObjectValue object = StrictSchema.object(root, sourceName, "$", "Game Descriptor");
    StrictSchema.rejectUnknown(object, sourceName, "$", ROOT_FIELDS, "Game Descriptor");
    Map<String, StrictJson.Value> fields = object.fields();

    String gameId =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, sourceName, "$", "gameId"),
            sourceName,
            "$.gameId",
            "gameId");
    String displayName =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, sourceName, "$", "displayName"),
            sourceName,
            "$.displayName",
            "displayName");
    String description =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, sourceName, "$", "description"),
            sourceName,
            "$.description",
            "description");

    MathModelRef mathModelRef =
        parseMathModelRef(
            StrictSchema.requireField(object, fields, sourceName, "$", "mathModelRef"), sourceName);
    BettingConfig betting =
        parseBetting(
            StrictSchema.requireField(object, fields, sourceName, "$", "betting"), sourceName);
    PresentationConfig presentation =
        parsePresentation(
            StrictSchema.requireField(object, fields, sourceName, "$", "presentation"), sourceName);

    return new GameDescriptor(
        gameId, displayName, description, mathModelRef, betting, presentation);
  }

  private static MathModelRef parseMathModelRef(StrictJson.Value value, String source) {
    StrictJson.ObjectValue object =
        StrictSchema.object(value, source, "$.mathModelRef", "mathModelRef");
    StrictSchema.rejectUnknown(object, source, "$.mathModelRef", REF_FIELDS, "mathModelRef");
    Map<String, StrictJson.Value> fields = object.fields();
    String mathModelId =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, source, "$.mathModelRef", "mathModelId"),
            source,
            "$.mathModelRef.mathModelId",
            "mathModelId");
    String activeVersion =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, source, "$.mathModelRef", "activeVersion"),
            source,
            "$.mathModelRef.activeVersion",
            "activeVersion");
    return new MathModelRef(mathModelId, activeVersion);
  }

  private static BettingConfig parseBetting(StrictJson.Value value, String source) {
    StrictJson.ObjectValue object = StrictSchema.object(value, source, "$.betting", "betting");
    StrictSchema.rejectUnknown(object, source, "$.betting", BETTING_FIELDS, "betting");
    Map<String, StrictJson.Value> fields = object.fields();

    StrictJson.ArrayValue coins =
        StrictSchema.array(
            StrictSchema.requireField(object, fields, source, "$.betting", "coinValuesMinorUnits"),
            source,
            "$.betting.coinValuesMinorUnits",
            "coinValuesMinorUnits");
    List<Long> coinValues = new ArrayList<>(coins.items().size());
    for (int i = 0; i < coins.items().size(); i++) {
      String path = "$.betting.coinValuesMinorUnits[" + i + "]";
      coinValues.add(
          StrictSchema.longValue(coins.items().get(i), source, path, "coinValuesMinorUnits[i]"));
    }
    long defaultCoin =
        StrictSchema.longValue(
            StrictSchema.requireField(
                object, fields, source, "$.betting", "defaultCoinValueMinorUnits"),
            source,
            "$.betting.defaultCoinValueMinorUnits",
            "defaultCoinValueMinorUnits");
    long maxWinMultiplier =
        StrictSchema.longValue(
            StrictSchema.requireField(object, fields, source, "$.betting", "maxWinMultiplier"),
            source,
            "$.betting.maxWinMultiplier",
            "maxWinMultiplier");
    return new BettingConfig(coinValues, defaultCoin, maxWinMultiplier);
  }

  private static PresentationConfig parsePresentation(StrictJson.Value value, String source) {
    StrictJson.ObjectValue object =
        StrictSchema.object(value, source, "$.presentation", "presentation");
    StrictSchema.rejectUnknown(
        object, source, "$.presentation", PRESENTATION_FIELDS, "presentation");
    Map<String, StrictJson.Value> fields = object.fields();
    String themeKey =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, source, "$.presentation", "themeKey"),
            source,
            "$.presentation.themeKey",
            "themeKey");
    int stripPreviewPadding =
        StrictSchema.intValue(
            StrictSchema.requireField(
                object, fields, source, "$.presentation", "stripPreviewPadding"),
            source,
            "$.presentation.stripPreviewPadding",
            "stripPreviewPadding");
    return new PresentationConfig(themeKey, stripPreviewPadding);
  }
}
