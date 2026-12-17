package com.gnovoab.casino.slot.math.config;

import com.gnovoab.casino.slot.math.kernel.BettingConfig;
import com.gnovoab.casino.slot.math.kernel.GameDescriptor;
import com.gnovoab.casino.slot.math.kernel.MathPack;
import com.gnovoab.casino.slot.math.kernel.PaylineDef;
import com.gnovoab.casino.slot.math.kernel.PaytableEntry;
import com.gnovoab.casino.slot.math.kernel.PaytableScope;
import com.gnovoab.casino.slot.math.kernel.Provenance;
import com.gnovoab.casino.slot.math.kernel.ReelSet;
import com.gnovoab.casino.slot.math.kernel.SymbolDef;
import com.gnovoab.casino.slot.math.kernel.SymbolRole;
import com.gnovoab.casino.slot.math.kernel.WeightedEntry;
import com.gnovoab.casino.slot.math.kernel.WeightedTable;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Single fail-fast validation suite shared by {@code ./gradlew check}, {@code verifySlotMath}, and
 * service startup. Implements architecture §11.5 gates 1–8 and spec §3.2, always reporting the
 * offending source file and JSON field path.
 */
public final class MathValidator {

  public static final long MIN_MONTE_CARLO_SPINS = 10_000_000L;
  public static final long EXACT_COMBINATION_LIMIT = 10_000_000L;
  private static final Pattern KEBAB_ID = Pattern.compile("^[a-z0-9][a-z0-9-]{0,63}$");
  private static final Pattern SEMVER =
      Pattern.compile("^(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)$");
  private static final Pattern SYMBOL_ID = Pattern.compile("^[A-Z0-9_]{1,24}$");

  private MathValidator() {}

  /** Gates 1–7 for a descriptor/pack binding, without requiring a verification report. */
  public static void validateWithoutReport(
      GameDescriptor descriptor,
      String descriptorSource,
      LoadedMathPack loadedPack,
      EffectiveLimits limits) {
    validateDescriptorBasics(descriptor, descriptorSource);
    validatePackAndBinding(descriptor, descriptorSource, loadedPack, limits);
  }

  /** Complete gates 1–8 validation including committed report mathHash parity. */
  public static void validateFull(
      GameDescriptor descriptor,
      String descriptorSource,
      LoadedMathPack loadedPack,
      VerificationReport report,
      String reportSource,
      EffectiveLimits limits) {
    validateFull(
        descriptor,
        descriptorSource,
        loadedPack,
        report,
        reportSource,
        limits,
        MIN_MONTE_CARLO_SPINS);
  }

  /**
   * Gate-8 report validation with an explicit spin-count floor. Production callers must use the
   * fixed 10,000,000-spin overload; the explicit floor exists only for deterministic verification
   * runner tests that exercise report generation with a small fixed spin count.
   */
  public static void validateFull(
      GameDescriptor descriptor,
      String descriptorSource,
      LoadedMathPack loadedPack,
      VerificationReport report,
      String reportSource,
      EffectiveLimits limits,
      long minimumSpinCount) {
    validateWithoutReport(descriptor, descriptorSource, loadedPack, limits);
    validateReport(loadedPack, report, reportSource, minimumSpinCount);
  }

  public static void validateDescriptorBasics(GameDescriptor descriptor, String source) {
    String gameId = requireNonBlank(descriptor.gameId(), source, "$.gameId", "gameId");
    if (!KEBAB_ID.matcher(gameId).matches()) {
      throw error(
          source, "$.gameId", "gameId must match ^[a-z0-9][a-z0-9-]{0,63}$ (got '" + gameId + "')");
    }
    TrademarkPolicy.check(source, "$.gameId", gameId, "gameId");
    String displayName =
        requireNonBlank(descriptor.displayName(), source, "$.displayName", "displayName");
    TrademarkPolicy.check(source, "$.displayName", displayName, "displayName");
    String description =
        requireNonBlank(descriptor.description(), source, "$.description", "description");
    TrademarkPolicy.check(source, "$.description", description, "description");
    String themeKey =
        requireNonBlank(
            descriptor.presentation().themeKey(),
            source,
            "$.presentation.themeKey",
            "presentation.themeKey");
    TrademarkPolicy.check(source, "$.presentation.themeKey", themeKey, "presentation.themeKey");
    if (descriptor.presentation().stripPreviewPadding() < 0) {
      throw error(source, "$.presentation.stripPreviewPadding", "stripPreviewPadding must be >= 0");
    }
    String mathModelId =
        requireNonBlank(
            descriptor.mathModelRef().mathModelId(),
            source,
            "$.mathModelRef.mathModelId",
            "mathModelRef.mathModelId");
    if (!KEBAB_ID.matcher(mathModelId).matches()) {
      throw error(
          source,
          "$.mathModelRef.mathModelId",
          "mathModelId must match ^[a-z0-9][a-z0-9-]{0,63}$ (got '" + mathModelId + "')");
    }
    TrademarkPolicy.check(
        source, "$.mathModelRef.mathModelId", mathModelId, "mathModelRef.mathModelId");
    String activeVersion =
        requireNonBlank(
            descriptor.mathModelRef().activeVersion(),
            source,
            "$.mathModelRef.activeVersion",
            "mathModelRef.activeVersion");
    if (!SEMVER.matcher(activeVersion).matches()) {
      throw error(
          source,
          "$.mathModelRef.activeVersion",
          "activeVersion must be SemVer MAJOR.MINOR.PATCH (got '" + activeVersion + "')");
    }
    TrademarkPolicy.check(
        source, "$.mathModelRef.activeVersion", activeVersion, "mathModelRef.activeVersion");

    BettingConfig betting = descriptor.betting();
    List<Long> coins = betting.coinValuesMinorUnits();
    if (coins.isEmpty()) {
      throw error(source, "$.betting.coinValuesMinorUnits", "must not be empty");
    }
    long previous = 0L;
    for (int i = 0; i < coins.size(); i++) {
      long coin = coins.get(i);
      if (coin <= 0L) {
        throw error(
            source,
            "$.betting.coinValuesMinorUnits[" + i + "]",
            "coin values must be positive integers");
      }
      if (i > 0 && coin <= previous) {
        throw error(
            source,
            "$.betting.coinValuesMinorUnits[" + i + "]",
            "coin values must be strictly ascending");
      }
      previous = coin;
    }
    long defaultCoin = betting.defaultCoinValueMinorUnits();
    if (!coins.contains(defaultCoin)) {
      throw error(
          source,
          "$.betting.defaultCoinValueMinorUnits",
          "defaultCoinValueMinorUnits must exist in coinValuesMinorUnits");
    }
    if (betting.maxWinMultiplier() <= 0L) {
      throw error(source, "$.betting.maxWinMultiplier", "maxWinMultiplier must be positive");
    }
  }

  private static void validatePackAndBinding(
      GameDescriptor descriptor,
      String descriptorSource,
      LoadedMathPack loadedPack,
      EffectiveLimits limits) {
    MathPack pack = loadedPack.pack();
    String source = loadedPack.sourceName();

    if (pack.schemaVersion() != 1) {
      throw error(source, "$.schemaVersion", "unsupported schemaVersion: " + pack.schemaVersion());
    }
    String modelId = requireNonBlank(pack.mathModelId(), source, "$.mathModelId", "mathModelId");
    if (!KEBAB_ID.matcher(modelId).matches()) {
      throw error(
          source,
          "$.mathModelId",
          "mathModelId must match ^[a-z0-9][a-z0-9-]{0,63}$ (got '" + modelId + "')");
    }
    TrademarkPolicy.check(source, "$.mathModelId", modelId, "mathModelId");
    String version = requireNonBlank(pack.version(), source, "$.version", "version");
    if (!SEMVER.matcher(version).matches()) {
      throw error(
          source, "$.version", "version must be SemVer MAJOR.MINOR.PATCH (got '" + version + "')");
    }
    TrademarkPolicy.check(source, "$.version", version, "version");
    String mechanicType =
        requireNonBlank(pack.mechanicType(), source, "$.mechanicType", "mechanicType");
    TrademarkPolicy.check(source, "$.mechanicType", mechanicType, "mechanicType");
    if (!"FIXED_PAYLINES".equals(pack.mechanicType())) {
      throw error(
          source,
          "$.mechanicType",
          "unsupported mechanicType '"
              + pack.mechanicType()
              + "' (Slice 1 supports FIXED_PAYLINES)");
    }
    if (pack.targetRtpBps() <= 0 || pack.targetRtpBps() >= 10_000) {
      throw error(
          source,
          "$.targetRtpBps",
          "targetRtpBps must be within (0, 10000), got " + pack.targetRtpBps());
    }

    if (!descriptor.mathModelRef().mathModelId().equals(pack.mathModelId())) {
      throw error(
          descriptorSource,
          "$.mathModelRef.mathModelId",
          "referenced mathModelId '"
              + descriptor.mathModelRef().mathModelId()
              + "' does not match Math Pack mathModelId '"
              + pack.mathModelId()
              + "'");
    }
    if (!descriptor.mathModelRef().activeVersion().equals(pack.version())) {
      throw error(
          descriptorSource,
          "$.mathModelRef.activeVersion",
          "referenced activeVersion '"
              + descriptor.mathModelRef().activeVersion()
              + "' does not match Math Pack version '"
              + pack.version()
              + "'");
    }

    validateProvenance(pack.provenance(), source);
    validateBoard(pack, source);
    validateSymbols(pack, source);
    validateEvaluation(pack, source);
    validatePaytable(pack, source);
    validateReelSets(pack, source);
    validateWeightedTables(pack, source);
    validateFeatures(pack, source);
    validateCaps(pack, source);
    validateBettingAndCeilings(descriptor, descriptorSource, pack, source, limits);
    validateWorstCaseOverflow(descriptor, descriptorSource, pack, source);
  }

  private static void validateProvenance(Provenance provenance, String source) {
    List<String> urls = provenance.referenceUrls();
    if (urls.isEmpty()) {
      throw error(source, "$.provenance.referenceUrls", "referenceUrls must not be empty");
    }
    for (int i = 0; i < urls.size(); i++) {
      String url =
          requireNonBlank(
              urls.get(i), source, "$.provenance.referenceUrls[" + i + "]", "referenceUrls[i]");
      TrademarkPolicy.check(
          source, "$.provenance.referenceUrls[" + i + "]", url, "provenance referenceUrl");
    }
    String license =
        requireNonBlank(provenance.license(), source, "$.provenance.license", "license");
    TrademarkPolicy.check(source, "$.provenance.license", license, "provenance license");
    String originality =
        requireNonBlank(
            provenance.originality(), source, "$.provenance.originality", "originality");
    TrademarkPolicy.check(
        source, "$.provenance.originality", originality, "provenance originality");
  }

  private static void validateBoard(MathPack pack, String source) {
    List<Integer> heights = pack.board().defaultReelHeights();
    if (heights.isEmpty()) {
      throw error(source, "$.board.defaultReelHeights", "defaultReelHeights must not be empty");
    }
    for (int i = 0; i < heights.size(); i++) {
      if (heights.get(i) < 1) {
        throw error(
            source, "$.board.defaultReelHeights[" + i + "]", "visible row height must be >= 1");
      }
    }
  }

  private static void validateSymbols(MathPack pack, String source) {
    if (pack.symbols().isEmpty()) {
      throw error(source, "$.symbols", "symbols must not be empty");
    }
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < pack.symbols().size(); i++) {
      String path = "$.symbols[" + i + "]";
      SymbolDef symbol = pack.symbols().get(i);
      String id = requireNonBlank(symbol.id(), source, path + ".id", "symbol id");
      if (!SYMBOL_ID.matcher(id).matches()) {
        throw error(
            source, path + ".id", "symbol id must match ^[A-Z0-9_]{1,24}$ (got '" + id + "')");
      }
      if (!seen.add(id)) {
        throw error(source, path + ".id", "duplicate symbol id '" + id + "'");
      }
      TrademarkPolicy.check(source, path + ".id", id, "symbol id");
      String label = requireNonBlank(symbol.label(), source, path + ".label", "symbol label");
      TrademarkPolicy.check(source, path + ".label", label, "symbol label");
    }
  }

  private static void validateEvaluation(MathPack pack, String source) {
    String mode = requireNonBlank(pack.evaluation().mode(), source, "$.evaluation.mode", "mode");
    TrademarkPolicy.check(source, "$.evaluation.mode", mode, "evaluation mode");
    if (!"PAYLINES_LEFT_TO_RIGHT".equals(mode)) {
      throw error(source, "$.evaluation.mode", "unsupported evaluation mode '" + mode + "'");
    }
    if (pack.evaluation().costInCredits() <= 0L) {
      throw error(source, "$.evaluation.costInCredits", "costInCredits must be a positive integer");
    }
    List<PaylineDef> paylines = pack.evaluation().paylines();
    if (paylines.isEmpty()) {
      throw error(source, "$.evaluation.paylines", "paylines must not be empty");
    }
    int reelCount = pack.board().defaultReelHeights().size();
    Set<String> ids = new HashSet<>();
    Set<List<Integer>> paths = new HashSet<>();
    for (int i = 0; i < paylines.size(); i++) {
      String path = "$.evaluation.paylines[" + i + "]";
      PaylineDef payline = paylines.get(i);
      String id = requireNonBlank(payline.id(), source, path + ".id", "payline id");
      TrademarkPolicy.check(source, path + ".id", id, "payline id");
      if (!ids.add(id)) {
        throw error(source, path + ".id", "duplicate payline id '" + id + "'");
      }
      List<Integer> rows = payline.rows();
      if (rows.size() != reelCount) {
        throw error(
            source,
            path + ".rows",
            "payline must define one row per reel (" + reelCount + "), got " + rows.size());
      }
      for (int reel = 0; reel < rows.size(); reel++) {
        int row = rows.get(reel);
        int height = pack.board().defaultReelHeights().get(reel);
        if (row < 0 || row >= height) {
          throw error(
              source,
              path + ".rows[" + reel + "]",
              "payline row " + row + " is out of bounds for visible height " + height);
        }
      }
      if (!paths.add(List.copyOf(rows))) {
        throw error(source, path + ".rows", "duplicate payline coordinate path");
      }
    }
  }

  private static void validatePaytable(MathPack pack, String source) {
    List<PaytableEntry> paytable = pack.paytable();
    if (paytable.isEmpty()) {
      throw error(source, "$.paytable", "paytable must not be empty");
    }
    Map<String, SymbolDef> symbolsById = new HashMap<>();
    for (SymbolDef symbol : pack.symbols()) {
      symbolsById.put(symbol.id(), symbol);
    }
    int reelCount = pack.board().defaultReelHeights().size();
    Set<String> keys = new HashSet<>();
    for (int i = 0; i < paytable.size(); i++) {
      String path = "$.paytable[" + i + "]";
      PaytableEntry entry = paytable.get(i);
      String paytableSymbolId =
          requireNonBlank(entry.symbolId(), source, path + ".symbolId", "paytable symbolId");
      TrademarkPolicy.check(source, path + ".symbolId", paytableSymbolId, "paytable symbolId");
      SymbolDef symbol = symbolsById.get(paytableSymbolId);
      if (symbol == null) {
        throw error(
            source,
            path + ".symbolId",
            "paytable references undeclared symbol '" + paytableSymbolId + "'");
      }
      if (entry.scope() == null) {
        throw error(source, path + ".scope", "paytable scope is required");
      }
      if (symbol.role() == SymbolRole.SCATTER && entry.scope() != PaytableScope.SCATTER) {
        throw error(
            source,
            path + ".scope",
            "SCATTER symbol '" + symbol.id() + "' may only declare SCATTER-scope paytable entries");
      }
      if (symbol.role() != SymbolRole.SCATTER && entry.scope() != PaytableScope.PAYLINE) {
        throw error(
            source,
            path + ".scope",
            symbol.role()
                + " symbol '"
                + symbol.id()
                + "' may only declare PAYLINE-scope paytable entries");
      }
      if (entry.matchCount() < 1 || entry.matchCount() > reelCount) {
        throw error(
            source,
            path + ".matchCount",
            "matchCount must be within [1, " + reelCount + "], got " + entry.matchCount());
      }
      if (entry.payInCredits() <= 0L) {
        throw error(source, path + ".payInCredits", "payInCredits must be a positive integer");
      }
      String key = entry.symbolId() + "|" + entry.matchCount() + "|" + entry.scope();
      if (!keys.add(key)) {
        throw error(
            source,
            path,
            "duplicate paytable key (symbolId="
                + entry.symbolId()
                + ", matchCount="
                + entry.matchCount()
                + ", scope="
                + entry.scope()
                + ")");
      }
    }
  }

  private static void validateReelSets(MathPack pack, String source) {
    List<ReelSet> reelSets = pack.reelSets();
    if (reelSets.isEmpty()) {
      throw error(source, "$.reelSets", "reelSets must not be empty");
    }
    Set<String> symbolIds = new HashSet<>();
    for (SymbolDef symbol : pack.symbols()) {
      symbolIds.add(symbol.id());
    }
    Set<String> ids = new HashSet<>();
    int baseCount = 0;
    int reelCount = pack.board().defaultReelHeights().size();
    for (int i = 0; i < reelSets.size(); i++) {
      String path = "$.reelSets[" + i + "]";
      ReelSet reelSet = reelSets.get(i);
      String reelSetId =
          requireNonBlank(reelSet.reelSetId(), source, path + ".reelSetId", "reelSetId");
      TrademarkPolicy.check(source, path + ".reelSetId", reelSetId, "reelSetId");
      if (!ids.add(reelSetId)) {
        throw error(source, path + ".reelSetId", "duplicate reelSetId '" + reelSetId + "'");
      }
      String reelSetMode = requireNonBlank(reelSet.mode(), source, path + ".mode", "reel set mode");
      TrademarkPolicy.check(source, path + ".mode", reelSetMode, "reel set mode");
      if (!"BASE".equals(reelSetMode)) {
        throw error(
            source,
            path + ".mode",
            "unsupported reel set mode '" + reelSetMode + "' (Slice 1 supports BASE)");
      }
      baseCount++;
      if (reelSet.reels().size() != reelCount) {
        throw error(
            source,
            path + ".reels",
            "BASE reel set must define exactly "
                + reelCount
                + " reel strips, got "
                + reelSet.reels().size());
      }
      for (int reel = 0; reel < reelSet.reels().size(); reel++) {
        String reelPath = path + ".reels[" + reel + "]";
        List<String> strip = reelSet.reels().get(reel);
        int visibleRows = pack.board().defaultReelHeights().get(reel);
        if (strip.size() < visibleRows) {
          throw error(
              source,
              reelPath,
              "reel strip length " + strip.size() + " is shorter than visible rows " + visibleRows);
        }
        for (int stop = 0; stop < strip.size(); stop++) {
          String symbolId = strip.get(stop);
          if (!symbolIds.contains(symbolId)) {
            throw error(
                source,
                reelPath + "[" + stop + "]",
                "reel strip references undeclared symbol '" + symbolId + "'");
          }
        }
      }
    }
    if (baseCount != 1) {
      throw error(source, "$.reelSets", "exactly one BASE reel set is required");
    }
  }

  private static void validateWeightedTables(MathPack pack, String source) {
    Set<String> symbolIds = new HashSet<>();
    for (SymbolDef symbol : pack.symbols()) {
      symbolIds.add(symbol.id());
    }
    Set<String> tableIds = new HashSet<>();
    for (int i = 0; i < pack.weightedTables().size(); i++) {
      String path = "$.weightedTables[" + i + "]";
      WeightedTable table = pack.weightedTables().get(i);
      String tableId = requireNonBlank(table.tableId(), source, path + ".tableId", "tableId");
      TrademarkPolicy.check(source, path + ".tableId", tableId, "weighted tableId");
      if (!tableIds.add(tableId)) {
        throw error(source, path + ".tableId", "duplicate weighted tableId '" + tableId + "'");
      }
      if (table.entries().isEmpty()) {
        throw error(source, path + ".entries", "weighted table entries must not be empty");
      }
      long total = 0L;
      for (int j = 0; j < table.entries().size(); j++) {
        String entryPath = path + ".entries[" + j + "]";
        WeightedEntry entry = table.entries().get(j);
        String weightedSymbolId =
            requireNonBlank(entry.symbolId(), source, entryPath + ".symbolId", "weighted symbolId");
        TrademarkPolicy.check(
            source, entryPath + ".symbolId", weightedSymbolId, "weighted symbolId");
        if (!symbolIds.contains(weightedSymbolId)) {
          throw error(
              source,
              entryPath + ".symbolId",
              "weighted table references undeclared symbol '" + weightedSymbolId + "'");
        }
        if (entry.weight() <= 0L) {
          throw error(source, entryPath + ".weight", "weight must be a positive integer");
        }
        try {
          total = Math.addExact(total, entry.weight());
        } catch (ArithmeticException ex) {
          throw new MathValidationException(
              source, entryPath + ".weight", "total weight overflows 64-bit", ex);
        }
      }
      if (total > Integer.MAX_VALUE) {
        throw error(
            source,
            path + ".entries",
            "total weight " + total + " exceeds Integer.MAX_VALUE for the int RngPort");
      }
    }
  }

  private static void validateFeatures(MathPack pack, String source) {
    if (!pack.features().isEmpty()) {
      String type = pack.features().get(0).type();
      if (type != null) {
        TrademarkPolicy.check(source, "$.features[0].type", type, "feature type");
      }
      throw error(source, "$.features[0].type", "unsupported feature type '" + type + "'");
    }
  }

  private static void validateCaps(MathPack pack, String source) {
    if (pack.maxFeatureSpins() < 0L) {
      throw error(source, "$.maxFeatureSpins", "maxFeatureSpins must be >= 0");
    }
    if (pack.maxFeatureSpins() != 0L) {
      throw error(
          source,
          "$.maxFeatureSpins",
          "maxFeatureSpins must be 0 when no free-spin feature exists");
    }
    if (pack.maxRespins() < 0L) {
      throw error(source, "$.maxRespins", "maxRespins must be >= 0");
    }
    if (pack.maxStepsPerRound() < 1L) {
      throw error(source, "$.maxStepsPerRound", "maxStepsPerRound must be >= 1");
    }
    boolean hasScatterScope = false;
    for (PaytableEntry entry : pack.paytable()) {
      if (entry.scope() == PaytableScope.SCATTER) {
        hasScatterScope = true;
        break;
      }
    }
    long minimumSteps = 1L + pack.evaluation().paylines().size() + (hasScatterScope ? 1L : 0L) + 1L;
    if (pack.maxStepsPerRound() < minimumSteps) {
      throw error(
          source,
          "$.maxStepsPerRound",
          "maxStepsPerRound must be >= "
              + minimumSteps
              + " to cover SPIN_LAND + all PAYLINE_WIN steps + optional SCATTER_WIN +"
              + " ROUND_COMPLETE");
    }
    if (pack.maxWinCapInCredits() < 1L) {
      throw error(source, "$.maxWinCapInCredits", "maxWinCapInCredits must be >= 1");
    }
  }

  private static void validateBettingAndCeilings(
      GameDescriptor descriptor,
      String descriptorSource,
      MathPack pack,
      String packSource,
      EffectiveLimits limits) {
    List<Long> coins = descriptor.betting().coinValuesMinorUnits();
    long minCoin = coins.get(0);
    long maxCoin = coins.get(coins.size() - 1);
    long cost = pack.evaluation().costInCredits();

    long minBet =
        checkedMultiply(
            descriptorSource,
            "$.betting.coinValuesMinorUnits[0]",
            minCoin,
            cost,
            "min bet (minCoin * costInCredits)");
    if (minBet < EffectiveLimits.MIN_BET_MINOR_UNITS) {
      throw error(
          descriptorSource,
          "$.betting.coinValuesMinorUnits[0]",
          "min bet "
              + minBet
              + " minor units is below the 0.01 PLAY minimum ("
              + EffectiveLimits.MIN_BET_MINOR_UNITS
              + " minor unit)");
    }
    long maxBet =
        checkedMultiply(
            descriptorSource,
            "$.betting.coinValuesMinorUnits[" + (coins.size() - 1) + "]",
            maxCoin,
            cost,
            "max bet (maxCoin * costInCredits)");
    if (maxBet > limits.maxWagerAmountMinorUnits()) {
      throw error(
          descriptorSource,
          "$.betting.coinValuesMinorUnits[" + (coins.size() - 1) + "]",
          "max bet "
              + maxBet
              + " minor units exceeds effectiveMaxWagerAmount "
              + limits.maxWagerAmountMinorUnits()
              + " minor units");
    }
    long payoutBound =
        checkedMultiply(
            descriptorSource,
            "$.betting.maxWinMultiplier",
            maxBet,
            descriptor.betting().maxWinMultiplier(),
            "maxBet * maxWinMultiplier");
    if (payoutBound > limits.maxPayoutAmountMinorUnits()) {
      throw error(
          descriptorSource,
          "$.betting.maxWinMultiplier",
          "max payout bound "
              + payoutBound
              + " minor units exceeds effectiveMaxPayoutAmount "
              + limits.maxPayoutAmountMinorUnits()
              + " minor units");
    }
    long capBound =
        checkedMultiply(
            packSource,
            "$.maxWinCapInCredits",
            cost,
            descriptor.betting().maxWinMultiplier(),
            "costInCredits * maxWinMultiplier");
    if (pack.maxWinCapInCredits() > capBound) {
      throw error(
          packSource,
          "$.maxWinCapInCredits",
          "maxWinCapInCredits "
              + pack.maxWinCapInCredits()
              + " exceeds costInCredits * maxWinMultiplier = "
              + capBound);
    }
  }

  private static void validateWorstCaseOverflow(
      GameDescriptor descriptor, String descriptorSource, MathPack pack, String packSource) {
    List<Long> coins = descriptor.betting().coinValuesMinorUnits();
    long maxCoin = coins.get(coins.size() - 1);
    long cost = pack.evaluation().costInCredits();
    int lastCoinIndex = coins.size() - 1;

    checkedMultiply(
        descriptorSource,
        "$.betting.coinValuesMinorUnits[" + lastCoinIndex + "]",
        maxCoin,
        cost,
        "worst-case maxCoin * costInCredits");
    long maxPaylineLineWin = 0L;
    long maxScatterWin = 0L;
    for (int i = 0; i < pack.paytable().size(); i++) {
      PaytableEntry entry = pack.paytable().get(i);
      long scaled =
          checkedMultiply(
              packSource,
              "$.paytable[" + i + "].payInCredits",
              entry.payInCredits(),
              maxCoin,
              "worst-case payInCredits * maxCoin");
      if (entry.scope() == PaytableScope.PAYLINE) {
        if (scaled > maxPaylineLineWin) {
          maxPaylineLineWin = scaled;
        }
      } else if (scaled > maxScatterWin) {
        maxScatterWin = scaled;
      }
    }
    long totalWorst = 0L;
    for (int line = 0; line < pack.evaluation().paylines().size(); line++) {
      totalWorst =
          checkedAdd(
              packSource,
              "$.paytable",
              totalWorst,
              maxPaylineLineWin,
              "worst-case sum of maximum payline wins");
    }
    checkedAdd(
        packSource,
        "$.paytable",
        totalWorst,
        maxScatterWin,
        "worst-case line plus scatter win sum");
    checkedMultiply(
        packSource,
        "$.maxWinCapInCredits",
        pack.maxWinCapInCredits(),
        maxCoin,
        "worst-case maxWinCapInCredits * maxCoin");
  }

  private static void validateReport(
      LoadedMathPack loadedPack,
      VerificationReport report,
      String reportSource,
      long minimumSpinCount) {
    MathPack pack = loadedPack.pack();
    if (!pack.mathModelId().equals(report.mathModelId())) {
      throw error(
          reportSource,
          "$.mathModelId",
          "report mathModelId '"
              + report.mathModelId()
              + "' does not match Math Pack '"
              + pack.mathModelId()
              + "'");
    }
    if (!pack.version().equals(report.mathVersion())) {
      throw error(
          reportSource,
          "$.mathVersion",
          "report mathVersion '"
              + report.mathVersion()
              + "' does not match Math Pack version '"
              + pack.version()
              + "'");
    }
    requireNonBlank(
        report.verificationMode(), reportSource, "$.verificationMode", "verificationMode");
    if (!"PASSED".equals(report.status())) {
      throw error(
          reportSource,
          "$.status",
          "verification status must be PASSED, got '" + report.status() + "'");
    }
    if (!loadedPack.mathHash().equals(report.mathHash())) {
      throw error(
          reportSource,
          "$.mathHash",
          "mathHash mismatch: committed report records '"
              + report.mathHash()
              + "' but loaded Math Pack canonical hash is '"
              + loadedPack.mathHash()
              + "'");
    }
    if (report.spinCount() < minimumSpinCount) {
      throw error(
          reportSource,
          "$.spinCount",
          "spinCount "
              + report.spinCount()
              + " is below the mandatory minimum "
              + minimumSpinCount);
    }
    if (report.shardCount() < 1 || (long) report.shardCount() > report.spinCount()) {
      throw error(
          reportSource,
          "$.shardCount",
          "shardCount must be within [1, spinCount], got " + report.shardCount());
    }
    if (!Double.isFinite(report.observedRtp())
        || report.observedRtp() <= 0.0
        || report.observedRtp() >= 1.0) {
      throw error(reportSource, "$.observedRtp", "observedRtp must be finite within (0, 1)");
    }
    if (!Double.isFinite(report.stdDev()) || report.stdDev() < 0.0) {
      throw error(reportSource, "$.stdDev", "stdDev must be finite and >= 0");
    }
    if (!Double.isFinite(report.hitFreq()) || report.hitFreq() < 0.0 || report.hitFreq() > 1.0) {
      throw error(reportSource, "$.hitFreq", "hitFreq must be finite within [0, 1]");
    }
    if (report.maxObservedWinCredits() < 0L
        || report.maxObservedWinCredits() > pack.maxWinCapInCredits()) {
      throw error(
          reportSource,
          "$.maxObservedWinCredits",
          "maxObservedWinCredits must be within [0, maxWinCapInCredits="
              + pack.maxWinCapInCredits()
              + "]");
    }
    if (!Double.isFinite(report.ci95Low())
        || !Double.isFinite(report.ci95High())
        || report.ci95Low() <= 0.0
        || report.ci95Low() >= 1.0
        || report.ci95High() <= 0.0
        || report.ci95High() >= 1.0) {
      throw error(reportSource, "$.ci95Low", "ci95Low and ci95High must be finite within (0, 1)");
    }
    if (report.ci95Low() >= report.ci95High()) {
      throw error(reportSource, "$.ci95Low", "ci95Low must be < ci95High");
    }
    if (report.observedRtp() < report.ci95Low() || report.observedRtp() > report.ci95High()) {
      throw error(reportSource, "$.observedRtp", "observedRtp must lie within [ci95Low, ci95High]");
    }
    double expectedHalfWidth =
        1.96
            * report.stdDev()
            / (Math.sqrt((double) report.spinCount()) * pack.evaluation().costInCredits());
    double actualHalfWidth = (report.ci95High() - report.ci95Low()) / 2.0;
    double midpoint = (report.ci95High() + report.ci95Low()) / 2.0;
    double tolerance = Math.max(1e-9, Math.abs(expectedHalfWidth) * 1e-6);
    if (Math.abs(actualHalfWidth - expectedHalfWidth) > tolerance) {
      throw error(
          reportSource,
          "$.ci95Low",
          "confidence interval half-width is inconsistent with stdDev, spinCount, and"
              + " costInCredits (expected ±"
              + expectedHalfWidth
              + ", got ±"
              + actualHalfWidth
              + ")");
    }
    if (Math.abs(midpoint - report.observedRtp()) > tolerance) {
      throw error(
          reportSource, "$.observedRtp", "observedRtp must be the midpoint of [ci95Low, ci95High]");
    }
    boolean requiresExactProof = requiresExactProof(pack);
    String expectedMode =
        requiresExactProof ? VerificationReport.MODE_EXACT_AND_MC : VerificationReport.MODE_MC_ONLY;
    if (!expectedMode.equals(report.verificationMode())) {
      throw error(
          reportSource,
          "$.verificationMode",
          "verificationMode must be '"
              + expectedMode
              + "' for this pack, got '"
              + report.verificationMode()
              + "'");
    }
    OptionalDouble exact = report.exactRtpBps();
    if (requiresExactProof && exact.isEmpty()) {
      throw error(
          reportSource,
          "$.exactRtpBps",
          "exactRtpBps is required for packs whose base reel stop combinations are <= "
              + EXACT_COMBINATION_LIMIT);
    }
    if (!requiresExactProof && exact.isPresent()) {
      throw error(
          reportSource,
          "$.exactRtpBps",
          "exactRtpBps must be omitted when base reel stop combinations exceed "
              + EXACT_COMBINATION_LIMIT);
    }
    if (exact.isPresent()) {
      double exactBps = exact.getAsDouble();
      if (!Double.isFinite(exactBps) || exactBps <= 0.0 || exactBps >= 10_000.0) {
        throw error(reportSource, "$.exactRtpBps", "exactRtpBps must be finite within (0, 10000)");
      }
      if (Math.abs(exactBps - pack.targetRtpBps()) > 5.0) {
        throw error(
            reportSource,
            "$.exactRtpBps",
            "exactRtpBps "
                + exactBps
                + " is outside ±5 bps tolerance of targetRtpBps "
                + pack.targetRtpBps());
      }
      double reference = exactBps / 10_000.0;
      if (reference < report.ci95Low() || reference > report.ci95High()) {
        throw error(
            reportSource, "$.ci95Low", "ci95 interval does not contain exact RTP " + reference);
      }
    } else {
      double reference = pack.targetRtpBps() / 10_000.0;
      if (reference < report.ci95Low() || reference > report.ci95High()) {
        throw error(
            reportSource, "$.ci95Low", "ci95 interval does not contain target RTP " + reference);
      }
    }
  }

  private static boolean requiresExactProof(MathPack pack) {
    long combinations = 1L;
    for (List<String> strip : pack.baseReelSet().reels()) {
      combinations *= strip.size();
      if (combinations > EXACT_COMBINATION_LIMIT) {
        return false;
      }
    }
    return true;
  }

  private static String requireNonBlank(String value, String source, String field, String label) {
    if (value == null || value.isBlank()) {
      throw error(source, field, label + " must be a non-empty string");
    }
    return value;
  }

  private static long checkedMultiply(
      String source, String field, long left, long right, String label) {
    try {
      return Math.multiplyExact(left, right);
    } catch (ArithmeticException ex) {
      throw new MathValidationException(source, field, label + " overflows 64-bit", ex);
    }
  }

  private static long checkedAdd(String source, String field, long left, long right, String label) {
    try {
      return Math.addExact(left, right);
    } catch (ArithmeticException ex) {
      throw new MathValidationException(source, field, label + " overflows 64-bit", ex);
    }
  }

  private static MathValidationException error(String source, String field, String reason) {
    return new MathValidationException(source, field, reason);
  }
}
