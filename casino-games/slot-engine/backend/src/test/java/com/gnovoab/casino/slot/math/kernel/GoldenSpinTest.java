package com.gnovoab.casino.slot.math.kernel;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.casino.slot.math.RngPort;
import com.gnovoab.casino.slot.math.config.GameDescriptorLoader;
import com.gnovoab.casino.slot.math.config.LoadedMathPack;
import com.gnovoab.casino.slot.math.verify.FixedStopRng;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Golden spins — classic-3reel v1.0.0 exact steps & totals (AC-MATH-2/10)")
class GoldenSpinTest {

  private static final MathPack PACK = KernelTestSupport.classicLoadedPack().pack();
  private static final SlotEvaluator EVALUATOR = new PaylineSlotEvaluator();

  private static final class RecordingRng implements RngPort {
    private final RngPort delegate;
    private final List<Integer> bounds = new ArrayList<>();

    private RecordingRng(RngPort delegate) {
      this.delegate = delegate;
    }

    @Override
    public int nextInt(int bound) {
      bounds.add(bound);
      return delegate.nextInt(bound);
    }
  }

  private static Evaluation evaluate(int coin, int... stops) {
    RecordingRng rng = new RecordingRng(new FixedStopRng(stops));
    Evaluation evaluation = EVALUATOR.evaluate(PACK, new BetContext(coin), rng);
    assertThat(rng.bounds).containsExactly(32, 32, 32);
    return evaluation;
  }

  @Test
  @DisplayName("Losing spin emits SPIN_LAND then ROUND_COMPLETE(0)")
  void losingSpin() {
    Evaluation evaluation = evaluate(1, 0, 0, 0);
    List<List<String>> board =
        List.of(
            List.of("MELON", "BAR", "ORANGE"),
            List.of("BAR", "ORANGE", "BAR"),
            List.of("CHERRY", "CHERRY", "SEVEN"));
    assertThat(evaluation.totalBetMinorUnits()).isEqualTo(5L);
    assertThat(evaluation.totalWinMinorUnits()).isZero();
    assertThat(evaluation.winningPaylineIds()).isEmpty();
    assertThat(evaluation.steps())
        .containsExactly(new StepEvent.SpinLand(board), new StepEvent.RoundComplete(0L));
  }

  @Test
  @DisplayName("AC-MATH-2 BELL x3 at coin 20: totalBet=100, lineWin=5000 minor units")
  void bellTripleCoin20ExactIntegerExample() {
    Evaluation evaluation = evaluate(20, 3, 9, 6);
    List<List<String>> board =
        List.of(
            List.of("ORANGE", "CHERRY", "BELL"),
            List.of("BAR", "LEMON", "BELL"),
            List.of("CHERRY", "MELON", "BELL"));
    assertThat(evaluation.totalBetMinorUnits()).isEqualTo(100L);
    assertThat(evaluation.totalWinMinorUnits()).isEqualTo(5_000L);
    assertThat(evaluation.winningPaylineIds()).containsExactly("LINE_3");
    assertThat(evaluation.steps())
        .containsExactly(
            new StepEvent.SpinLand(board),
            new StepEvent.PaylineWin("LINE_3", "BELL", 3, 5_000L),
            new StepEvent.RoundComplete(5_000L));
  }

  @Test
  @DisplayName("Multi-line simultaneous win emits one PAYLINE_WIN per line in payline order")
  void multiLineWin() {
    Evaluation evaluation = evaluate(1, 10, 17, 4);
    List<List<String>> board =
        List.of(
            List.of("MELON", "CHERRY", "CHERRY"),
            List.of("MELON", "CHERRY", "CHERRY"),
            List.of("MELON", "CHERRY", "CHERRY"));
    assertThat(evaluation.totalWinMinorUnits()).isEqualTo(55L);
    assertThat(evaluation.winningPaylineIds())
        .containsExactly("LINE_1", "LINE_2", "LINE_3", "LINE_5");
    assertThat(evaluation.steps())
        .containsExactly(
            new StepEvent.SpinLand(board),
            new StepEvent.PaylineWin("LINE_1", "CHERRY", 3, 10L),
            new StepEvent.PaylineWin("LINE_2", "MELON", 3, 30L),
            new StepEvent.PaylineWin("LINE_3", "CHERRY", 3, 10L),
            new StepEvent.PaylineWin("LINE_5", "CHERRY", 2, 5L),
            new StepEvent.RoundComplete(55L));
  }

  @Test
  @DisplayName("Highest-paying symbol SEVEN x3 pays 400 credits")
  void topSymbolWin() {
    Evaluation evaluation = evaluate(1, 5, 4, 0);
    List<List<String>> board =
        List.of(
            List.of("BELL", "ORANGE", "SEVEN"),
            List.of("ORANGE", "LEMON", "SEVEN"),
            List.of("CHERRY", "CHERRY", "SEVEN"));
    assertThat(evaluation.totalWinMinorUnits()).isEqualTo(400L);
    assertThat(evaluation.steps())
        .containsExactly(
            new StepEvent.SpinLand(board),
            new StepEvent.PaylineWin("LINE_3", "SEVEN", 3, 400L),
            new StepEvent.RoundComplete(400L));
  }

  @Test
  @DisplayName(
      "AC-MATH-1: descriptor presentation/coin edit keeps pack hash and concrete spin outcome identical")
  void descriptorEditDoesNotChangeConcreteSpin() throws Exception {
    LoadedMathPack before = KernelTestSupport.classicLoadedPack();
    String descriptorJson;
    try (InputStream stream =
        GoldenSpinTest.class
            .getClassLoader()
            .getResourceAsStream("slots/games/classic-3reel.json")) {
      assertThat(stream).isNotNull();
      descriptorJson = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    }
    String edited =
        descriptorJson
            .replace("\"stripPreviewPadding\": 1", "\"stripPreviewPadding\": 3")
            .replace("\"defaultCoinValueMinorUnits\": 20", "\"defaultCoinValueMinorUnits\": 50");
    GameDescriptor descriptor =
        GameDescriptorLoader.parse(
            edited.getBytes(StandardCharsets.UTF_8), "slots/games/classic-3reel.json");
    assertThat(descriptor.presentation().stripPreviewPadding()).isEqualTo(3);
    assertThat(descriptor.betting().defaultCoinValueMinorUnits()).isEqualTo(50L);
    LoadedMathPack after = KernelTestSupport.classicLoadedPack();
    assertThat(after.mathHash()).isEqualTo(before.mathHash());

    RecordingRng rngBefore = new RecordingRng(new FixedStopRng(3, 9, 6));
    RecordingRng rngAfter = new RecordingRng(new FixedStopRng(3, 9, 6));
    Evaluation beforeSpin = EVALUATOR.evaluate(before.pack(), new BetContext(20), rngBefore);
    Evaluation afterSpin = EVALUATOR.evaluate(after.pack(), new BetContext(20), rngAfter);
    assertThat(afterSpin).isEqualTo(beforeSpin);
    assertThat(afterSpin.totalWinMinorUnits()).isEqualTo(5_000L);
    assertThat(rngBefore.bounds).containsExactly(32, 32, 32);
    assertThat(rngAfter.bounds).isEqualTo(rngBefore.bounds);
  }

  @Test
  @DisplayName("Win-cap boundary: stops (25,14,21) raw 505 clamps to 500 credits")
  void winCapBoundaryRaw505Clamps() {
    Evaluation coinOne = evaluate(1, 25, 14, 21);
    List<List<String>> board =
        List.of(
            List.of("BELL", "LEMON", "CHERRY"),
            List.of("BELL", "BELL", "CHERRY"),
            List.of("BELL", "ORANGE", "BELL"));
    assertThat(coinOne.totalWinMinorUnits()).isEqualTo(500L);
    assertThat(coinOne.steps())
        .containsExactly(
            new StepEvent.SpinLand(board),
            new StepEvent.PaylineWin("LINE_2", "BELL", 3, 250L),
            new StepEvent.PaylineWin("LINE_3", "CHERRY", 2, 5L),
            new StepEvent.PaylineWin("LINE_4", "BELL", 3, 250L),
            new StepEvent.RoundComplete(500L));

    Evaluation coinTwenty = evaluate(20, 25, 14, 21);
    assertThat(coinTwenty.totalBetMinorUnits()).isEqualTo(100L);
    assertThat(coinTwenty.totalWinMinorUnits()).isEqualTo(10_000L);
    assertThat(coinTwenty.steps())
        .containsExactly(
            new StepEvent.SpinLand(board),
            new StepEvent.PaylineWin("LINE_2", "BELL", 3, 5_000L),
            new StepEvent.PaylineWin("LINE_3", "CHERRY", 2, 100L),
            new StepEvent.PaylineWin("LINE_4", "BELL", 3, 5_000L),
            new StepEvent.RoundComplete(10_000L));
  }

  @Test
  @DisplayName("Win-cap boundary: stops (3,13,21) raw 500 stays exactly at cap 500 credits")
  void winCapBoundaryRaw500() {
    Evaluation evaluation = evaluate(1, 3, 13, 21);
    List<List<String>> board =
        List.of(
            List.of("ORANGE", "CHERRY", "BELL"),
            List.of("ORANGE", "BELL", "BELL"),
            List.of("BELL", "ORANGE", "BELL"));
    assertThat(evaluation.totalWinMinorUnits()).isEqualTo(500L);
    assertThat(evaluation.steps())
        .containsExactly(
            new StepEvent.SpinLand(board),
            new StepEvent.PaylineWin("LINE_3", "BELL", 3, 250L),
            new StepEvent.PaylineWin("LINE_5", "BELL", 3, 250L),
            new StepEvent.RoundComplete(500L));
  }
}
