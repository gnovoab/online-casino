package com.gnovoab.casino.slot.math.kernel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.math.verify.FixedStopRng;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("WILD/SCATTER kernel semantics — Slice 1b config-only reuse fixtures (§11.3)")
class WildScatterSemanticsTest {

  private static final SymbolDef CHERRY = new SymbolDef("CHERRY", "Cherry", SymbolRole.REGULAR);
  private static final SymbolDef BELL = new SymbolDef("BELL", "Bell", SymbolRole.REGULAR);
  private static final SymbolDef WILD = new SymbolDef("WILD", "Wild", SymbolRole.WILD);
  private static final SymbolDef SCAT1 = new SymbolDef("SCAT1", "Scatter 1", SymbolRole.SCATTER);
  private static final SymbolDef SCAT2 = new SymbolDef("SCAT2", "Scatter 2", SymbolRole.SCATTER);
  private static final SlotEvaluator EVALUATOR = new PaylineSlotEvaluator();

  private static Evaluation evaluate(MathPack pack, int... stops) {
    return EVALUATOR.evaluate(pack, new BetContext(1L), new FixedStopRng(stops));
  }

  @Test
  @DisplayName("WILD substitutes for a regular candidate symbol on a payline")
  void wildSubstitutesForRegular() {
    MathPack pack =
        KernelTestSupport.singleRowPack(
            List.of(CHERRY, BELL, WILD),
            List.of(new PaytableEntry("CHERRY", 3, PaytableScope.PAYLINE, 100L)),
            List.of("WILD", "CHERRY", "CHERRY"),
            1000L,
            7L);
    Evaluation evaluation = evaluate(pack, 0, 0, 0);
    assertThat(evaluation.totalWinMinorUnits()).isEqualTo(100L);
    assertThat(evaluation.steps())
        .containsExactly(
            new StepEvent.SpinLand(List.of(List.of("WILD"), List.of("CHERRY"), List.of("CHERRY"))),
            new StepEvent.PaylineWin("L1", "CHERRY", 3, 100L),
            new StepEvent.RoundComplete(100L));
  }

  @Test
  @DisplayName("All-WILD line evaluates every PAYLINE candidate and pays the highest")
  void allWildLinePaysHighestCandidate() {
    MathPack pack =
        KernelTestSupport.singleRowPack(
            List.of(CHERRY, BELL, WILD),
            List.of(
                new PaytableEntry("CHERRY", 3, PaytableScope.PAYLINE, 100L),
                new PaytableEntry("BELL", 3, PaytableScope.PAYLINE, 80L),
                new PaytableEntry("WILD", 3, PaytableScope.PAYLINE, 200L)),
            List.of("WILD", "WILD", "WILD"),
            1000L,
            7L);
    Evaluation evaluation = evaluate(pack, 0, 0, 0);
    assertThat(evaluation.totalWinMinorUnits()).isEqualTo(200L);
    assertThat(evaluation.steps())
        .containsExactly(
            new StepEvent.SpinLand(List.of(List.of("WILD"), List.of("WILD"), List.of("WILD"))),
            new StepEvent.PaylineWin("L1", "WILD", 3, 200L),
            new StepEvent.RoundComplete(200L));
  }

  @Test
  @DisplayName("Equal-pay candidates tie-break by earliest symbol in pack symbols[] order")
  void tieBreakUsesEarliestSymbolOrder() {
    MathPack pack =
        KernelTestSupport.singleRowPack(
            List.of(CHERRY, BELL, WILD),
            List.of(
                new PaytableEntry("CHERRY", 3, PaytableScope.PAYLINE, 50L),
                new PaytableEntry("BELL", 3, PaytableScope.PAYLINE, 50L)),
            List.of("WILD", "WILD", "WILD"),
            1000L,
            7L);
    Evaluation evaluation = evaluate(pack, 0, 0, 0);
    assertThat(evaluation.steps())
        .containsExactly(
            new StepEvent.SpinLand(List.of(List.of("WILD"), List.of("WILD"), List.of("WILD"))),
            new StepEvent.PaylineWin("L1", "CHERRY", 3, 50L),
            new StepEvent.RoundComplete(50L));
  }

  @Test
  @DisplayName("WILD symbol may carry its own PAYLINE paytable entry for a leading WILD run")
  void wildOwnPaylineEntry() {
    MathPack pack =
        KernelTestSupport.singleRowPack(
            List.of(CHERRY, WILD),
            List.of(
                new PaytableEntry("CHERRY", 3, PaytableScope.PAYLINE, 100L),
                new PaytableEntry("WILD", 2, PaytableScope.PAYLINE, 150L)),
            List.of("WILD", "WILD", "CHERRY"),
            1000L,
            7L);
    Evaluation evaluation = evaluate(pack, 0, 0, 0);
    assertThat(evaluation.totalWinMinorUnits()).isEqualTo(150L);
    assertThat(evaluation.steps())
        .containsExactly(
            new StepEvent.SpinLand(List.of(List.of("WILD"), List.of("WILD"), List.of("CHERRY"))),
            new StepEvent.PaylineWin("L1", "WILD", 2, 150L),
            new StepEvent.RoundComplete(150L));
  }

  @Test
  @DisplayName("WILD never substitutes for SCATTER on a payline")
  void wildNeverMatchesScatter() {
    MathPack pack =
        KernelTestSupport.pack(
            List.of(WILD, SCAT1, CHERRY),
            List.of(new PaylineDef("L1", List.of(0, 0, 0))),
            List.of(
                new PaytableEntry("WILD", 3, PaytableScope.PAYLINE, 999L),
                new PaytableEntry("WILD", 2, PaytableScope.PAYLINE, 20L),
                new PaytableEntry("SCAT1", 2, PaytableScope.SCATTER, 5L)),
            List.of(List.of("WILD"), List.of("WILD"), List.of("SCAT1")),
            List.of(1, 1, 1),
            1L,
            1000L,
            7L);
    Evaluation evaluation = evaluate(pack, 0, 0, 0);
    assertThat(evaluation.totalWinMinorUnits()).isEqualTo(20L);
    assertThat(evaluation.steps())
        .containsExactly(
            new StepEvent.SpinLand(List.of(List.of("WILD"), List.of("WILD"), List.of("SCAT1"))),
            new StepEvent.PaylineWin("L1", "WILD", 2, 20L),
            new StepEvent.RoundComplete(20L));
  }

  @Test
  @DisplayName("Scatter board-count thresholds pay the greatest matchCount <= count with one step")
  void scatterCountThresholds() {
    List<SymbolDef> symbols = List.of(CHERRY, SCAT1);
    List<PaytableEntry> paytable =
        List.of(
            new PaytableEntry("CHERRY", 3, PaytableScope.PAYLINE, 100L),
            new PaytableEntry("SCAT1", 2, PaytableScope.SCATTER, 5L),
            new PaytableEntry("SCAT1", 3, PaytableScope.SCATTER, 25L));

    MathPack oneScatterPack =
        KernelTestSupport.singleRowPack(
            symbols, paytable, List.of("SCAT1", "CHERRY", "CHERRY"), 1000L, 7L);
    Evaluation one = evaluate(oneScatterPack, 0, 0, 0);
    assertThat(one.totalWinMinorUnits()).isZero();
    assertThat(one.steps())
        .containsExactly(
            new StepEvent.SpinLand(List.of(List.of("SCAT1"), List.of("CHERRY"), List.of("CHERRY"))),
            new StepEvent.RoundComplete(0L));

    MathPack twoScatterPack =
        KernelTestSupport.singleRowPack(
            symbols, paytable, List.of("SCAT1", "SCAT1", "CHERRY"), 1000L, 7L);
    Evaluation two = evaluate(twoScatterPack, 0, 0, 0);
    assertThat(two.totalWinMinorUnits()).isEqualTo(5L);
    assertThat(two.steps())
        .containsExactly(
            new StepEvent.SpinLand(List.of(List.of("SCAT1"), List.of("SCAT1"), List.of("CHERRY"))),
            new StepEvent.ScatterWin("SCAT1", 2, 5L, 5L),
            new StepEvent.RoundComplete(5L));

    MathPack threeScatterPack =
        KernelTestSupport.singleRowPack(
            symbols, paytable, List.of("SCAT1", "SCAT1", "SCAT1"), 1000L, 7L);
    Evaluation three = evaluate(threeScatterPack, 0, 0, 0);
    assertThat(three.totalWinMinorUnits()).isEqualTo(25L);
    assertThat(three.steps())
        .containsExactly(
            new StepEvent.SpinLand(List.of(List.of("SCAT1"), List.of("SCAT1"), List.of("SCAT1"))),
            new StepEvent.ScatterWin("SCAT1", 3, 25L, 25L),
            new StepEvent.RoundComplete(25L));
  }

  @Test
  @DisplayName("Multiple scatter symbols choose highest pay, tie-breaking by symbols[] order")
  void multipleScatterSymbols() {
    List<PaytableEntry> tiePaytable =
        List.of(
            new PaytableEntry("SCAT1", 1, PaytableScope.SCATTER, 10L),
            new PaytableEntry("SCAT2", 1, PaytableScope.SCATTER, 10L));
    MathPack tiePack =
        KernelTestSupport.singleRowPack(
            List.of(SCAT1, SCAT2), tiePaytable, List.of("SCAT1", "SCAT2", "SCAT1"), 1000L, 7L);
    Evaluation tie = evaluate(tiePack, 0, 0, 0);
    assertThat(tie.totalWinMinorUnits()).isEqualTo(10L);
    assertThat(tie.steps())
        .containsExactly(
            new StepEvent.SpinLand(List.of(List.of("SCAT1"), List.of("SCAT2"), List.of("SCAT1"))),
            new StepEvent.ScatterWin("SCAT1", 2, 10L, 10L),
            new StepEvent.RoundComplete(10L));

    List<PaytableEntry> higherPaytable =
        List.of(
            new PaytableEntry("SCAT1", 1, PaytableScope.SCATTER, 10L),
            new PaytableEntry("SCAT2", 1, PaytableScope.SCATTER, 20L));
    MathPack higherPack =
        KernelTestSupport.singleRowPack(
            List.of(SCAT1, SCAT2), higherPaytable, List.of("SCAT1", "SCAT2", "SCAT1"), 1000L, 7L);
    Evaluation higher = evaluate(higherPack, 0, 0, 0);
    assertThat(higher.totalWinMinorUnits()).isEqualTo(20L);
    assertThat(higher.steps())
        .containsExactly(
            new StepEvent.SpinLand(List.of(List.of("SCAT1"), List.of("SCAT2"), List.of("SCAT1"))),
            new StepEvent.ScatterWin("SCAT2", 1, 20L, 20L),
            new StepEvent.RoundComplete(20L));
  }

  @Test
  @DisplayName(
      "Scatter count is per SCATTER symbol, not aggregated across different scatter symbols")
  void scatterCountsArePerSymbolNotAggregate() {
    List<SymbolDef> symbols = List.of(CHERRY, SCAT1, SCAT2);
    List<PaytableEntry> paytable =
        List.of(
            new PaytableEntry("SCAT1", 2, PaytableScope.SCATTER, 5L),
            new PaytableEntry("SCAT2", 2, PaytableScope.SCATTER, 5L));
    MathPack pack =
        KernelTestSupport.singleRowPack(
            symbols, paytable, List.of("SCAT1", "SCAT2", "CHERRY"), 1000L, 7L);
    Evaluation evaluation = evaluate(pack, 0, 0, 0);
    assertThat(evaluation.totalWinMinorUnits()).isZero();
    assertThat(evaluation.steps())
        .containsExactly(
            new StepEvent.SpinLand(List.of(List.of("SCAT1"), List.of("SCAT2"), List.of("CHERRY"))),
            new StepEvent.RoundComplete(0L));
  }

  @Test
  @DisplayName("Mixed line + scatter wins sum then clamp once at maxWinCapInCredits")
  void mixedLineScatterAndCap() {
    List<SymbolDef> symbols = List.of(CHERRY, SCAT1);
    List<PaytableEntry> paytable =
        List.of(
            new PaytableEntry("CHERRY", 3, PaytableScope.PAYLINE, 100L),
            new PaytableEntry("SCAT1", 3, PaytableScope.SCATTER, 50L));
    List<List<String>> reels =
        List.of(List.of("CHERRY", "SCAT1"), List.of("CHERRY", "SCAT1"), List.of("CHERRY", "SCAT1"));
    MathPack pack =
        KernelTestSupport.pack(
            symbols,
            List.of(new PaylineDef("L1", List.of(0, 0, 0))),
            paytable,
            reels,
            List.of(2, 2, 2),
            1L,
            120L,
            7L);
    Evaluation evaluation = evaluate(pack, 0, 0, 0);
    assertThat(evaluation.totalWinMinorUnits()).isEqualTo(120L);
    List<List<String>> board =
        List.of(List.of("CHERRY", "SCAT1"), List.of("CHERRY", "SCAT1"), List.of("CHERRY", "SCAT1"));
    assertThat(evaluation.steps())
        .containsExactly(
            new StepEvent.SpinLand(board),
            new StepEvent.PaylineWin("L1", "CHERRY", 3, 100L),
            new StepEvent.ScatterWin("SCAT1", 3, 50L, 50L),
            new StepEvent.RoundComplete(120L));
  }

  @Test
  @DisplayName("Step count over maxStepsPerRound fails the evaluation assertion")
  void stepCapAssertion() {
    MathPack pack =
        KernelTestSupport.singleRowPack(
            List.of(CHERRY, SCAT1),
            List.of(
                new PaytableEntry("CHERRY", 3, PaytableScope.PAYLINE, 100L),
                new PaytableEntry("SCAT1", 2, PaytableScope.SCATTER, 5L)),
            List.of("SCAT1", "SCAT1", "CHERRY"),
            1000L,
            1L);
    assertThatThrownBy(() -> evaluate(pack, 0, 0, 0))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("maxStepsPerRound");
  }

  @Test
  @DisplayName("Invalid mode, coin value and RNG bounds are rejected")
  void invalidInputsRejected() {
    MathPack valid =
        KernelTestSupport.singleRowPack(
            List.of(CHERRY),
            List.of(new PaytableEntry("CHERRY", 3, PaytableScope.PAYLINE, 10L)),
            List.of("CHERRY", "CHERRY", "CHERRY"),
            100L,
            7L);
    assertThatThrownBy(
            () -> EVALUATOR.evaluate(valid, new BetContext(0L), new FixedStopRng(0, 0, 0)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("coin");
    assertThatThrownBy(() -> EVALUATOR.evaluate(valid, new BetContext(1L), bound -> bound))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("stop");
    assertThatThrownBy(() -> EVALUATOR.evaluate(valid, new BetContext(1L), bound -> -1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("stop");

    MathPack wrongMode =
        new MathPack(
            1,
            "m",
            "1.0.0",
            "WAY",
            9600,
            new Provenance(List.of("r"), "l", "o"),
            new Board(List.of(1, 1, 1)),
            List.of(CHERRY),
            new EvaluationRules("WAYS", 1L, List.of(new PaylineDef("L1", List.of(0, 0, 0)))),
            List.of(new PaytableEntry("CHERRY", 3, PaytableScope.PAYLINE, 10L)),
            List.of(
                new ReelSet(
                    "BASE",
                    "BASE",
                    List.of(List.of("CHERRY"), List.of("CHERRY"), List.of("CHERRY")))),
            List.of(),
            List.of(),
            0L,
            0L,
            7L,
            100L);
    assertThatThrownBy(
            () -> EVALUATOR.evaluate(wrongMode, new BetContext(1L), new FixedStopRng(0, 0, 0)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("mode");
  }

  @Test
  @DisplayName("Kernel plan rejects unknown strip symbols and BASE reel-set misuse")
  void planRejectsInvalidReelConfiguration() {
    MathPack unknownSymbol =
        KernelTestSupport.singleRowPack(
            List.of(CHERRY),
            List.of(new PaytableEntry("CHERRY", 3, PaytableScope.PAYLINE, 10L)),
            List.of("NOPE", "CHERRY", "CHERRY"),
            100L,
            7L);
    assertThatThrownBy(
            () -> EVALUATOR.evaluate(unknownSymbol, new BetContext(1L), new FixedStopRng(0, 0, 0)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("unknown symbol");
    ReelSet base = new ReelSet("BASE", "BASE", List.of(List.of("CHERRY")));
    MathPack duplicateBase =
        new MathPack(
            1,
            "m",
            "1.0.0",
            "FIXED_PAYLINES",
            9600,
            new Provenance(List.of("r"), "l", "o"),
            new Board(List.of(1)),
            List.of(CHERRY),
            new EvaluationRules(
                "PAYLINES_LEFT_TO_RIGHT", 1L, List.of(new PaylineDef("L1", List.of(0)))),
            List.of(new PaytableEntry("CHERRY", 1, PaytableScope.PAYLINE, 1L)),
            List.of(base, base),
            List.of(),
            List.of(),
            0L,
            0L,
            7L,
            100L);
    assertThatThrownBy(duplicateBase::baseReelSet)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("multiple BASE");

    MathPack missingBase =
        new MathPack(
            1,
            "m",
            "1.0.0",
            "FIXED_PAYLINES",
            9600,
            new Provenance(List.of("r"), "l", "o"),
            new Board(List.of(1)),
            List.of(CHERRY),
            new EvaluationRules(
                "PAYLINES_LEFT_TO_RIGHT", 1L, List.of(new PaylineDef("L1", List.of(0)))),
            List.of(new PaytableEntry("CHERRY", 1, PaytableScope.PAYLINE, 1L)),
            List.of(),
            List.of(),
            List.of(),
            0L,
            0L,
            7L,
            100L);
    assertThatThrownBy(missingBase::baseReelSet)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("missing BASE");
  }
}
