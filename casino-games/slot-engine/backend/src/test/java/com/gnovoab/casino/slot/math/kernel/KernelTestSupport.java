package com.gnovoab.casino.slot.math.kernel;

import com.gnovoab.casino.slot.math.config.LoadedMathPack;
import com.gnovoab.casino.slot.math.config.MathPackLoader;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;

final class KernelTestSupport {

  private KernelTestSupport() {}

  static LoadedMathPack classicLoadedPack() {
    try (InputStream stream =
        KernelTestSupport.class
            .getClassLoader()
            .getResourceAsStream("slots/math/classic-3reel/1.0.0.json")) {
      if (stream == null) {
        throw new IllegalStateException("Missing classic-3reel pack resource");
      }
      return MathPackLoader.parse(stream.readAllBytes(), "slots/math/classic-3reel/1.0.0.json");
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
  }

  static MathPack pack(
      List<SymbolDef> symbols,
      List<PaylineDef> paylines,
      List<PaytableEntry> paytable,
      List<List<String>> reels,
      List<Integer> heights,
      long costInCredits,
      long maxWinCapInCredits,
      long maxStepsPerRound) {
    return new MathPack(
        1,
        "test-model",
        "1.0.0",
        "FIXED_PAYLINES",
        9600,
        new Provenance(List.of("workspace:test"), "original", "original"),
        new Board(heights),
        symbols,
        new EvaluationRules("PAYLINES_LEFT_TO_RIGHT", costInCredits, paylines),
        paytable,
        List.of(new ReelSet("BASE", "BASE", reels)),
        List.of(),
        List.of(),
        0L,
        0L,
        maxStepsPerRound,
        maxWinCapInCredits);
  }

  static MathPack singleRowPack(
      List<SymbolDef> symbols,
      List<PaytableEntry> paytable,
      List<String> reelSymbols,
      long maxWinCapInCredits,
      long maxStepsPerRound) {
    List<List<String>> reels = reelSymbols.stream().<List<String>>map(List::of).toList();
    return pack(
        symbols,
        List.of(new PaylineDef("L1", List.of(0, 0, 0))),
        paytable,
        reels,
        List.of(1, 1, 1),
        1L,
        maxWinCapInCredits,
        maxStepsPerRound);
  }
}
