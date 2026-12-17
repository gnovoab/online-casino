package com.gnovoab.virtualsports.football.engine.match.simulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.engine.match.SelectionResultValue;
import com.gnovoab.virtualsports.football.engine.simulation.RngPort;
import com.gnovoab.virtualsports.football.engine.simulation.SeededRng;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Engine deterministic match simulation and outcome resolution")
class MatchSimulatorTest {

  @Test
  @DisplayName("simulate replays identical result for the same seed")
  void replaysSameResultForSameSeed() {
    MatchSimulator simulator = new MatchSimulator(SeededRng::new);

    assertThat(simulator.simulate(42L)).isEqualTo(simulator.simulate(42L));
    assertThat(simulator.simulate(42L)).isEqualTo(new MatchSimulationResult(2, 2, false));
  }

  @Test
  @DisplayName("scripted rolls produce home win, draw, away win, and void outcomes")
  void mapsScriptedRolls() {
    MatchSimulator homeWin = new MatchSimulator(seed -> new ScriptedRng(List.of(0, 1, 2, 3, 4, 5)));
    assertThat(homeWin.simulate(1L)).isEqualTo(new MatchSimulationResult(6, 0, false));

    MatchSimulator draw =
        new MatchSimulator(seed -> new ScriptedRng(List.of(3000, 3000, 3000, 3000)));
    assertThat(draw.simulate(1L)).isEqualTo(new MatchSimulationResult(0, 4, false));

    MatchSimulator voided = new MatchSimulator(seed -> new ScriptedRng(List.of(0, 99999)));
    assertThat(voided.simulate(1L)).isEqualTo(new MatchSimulationResult(1, 0, true));
  }

  @Test
  @DisplayName("boundary rolls and the 90th minute are handled deterministically")
  void boundaryRollsAndMinute90() {
    java.util.List<Integer> awayBoundary = new java.util.ArrayList<>();
    awayBoundary.add(2500);
    for (int i = 0; i < 89; i++) {
      awayBoundary.add(50_000);
    }
    assertThat(new MatchSimulator(seed -> new ScriptedRng(awayBoundary)).simulate(1L))
        .isEqualTo(new MatchSimulationResult(0, 1, false));

    java.util.List<Integer> noGoalBoundary = new java.util.ArrayList<>();
    noGoalBoundary.add(4800);
    for (int i = 0; i < 89; i++) {
      noGoalBoundary.add(99_998);
    }
    assertThat(new MatchSimulator(seed -> new ScriptedRng(noGoalBoundary)).simulate(1L))
        .isEqualTo(new MatchSimulationResult(0, 0, false));

    java.util.List<Integer> lateGoal = new java.util.ArrayList<>();
    for (int i = 0; i < 89; i++) {
      lateGoal.add(50_000);
    }
    lateGoal.add(0);
    assertThat(new MatchSimulator(seed -> new ScriptedRng(lateGoal)).simulate(1L))
        .isEqualTo(new MatchSimulationResult(1, 0, false));
  }

  @Test
  @DisplayName("configured match duration controls simulation tick count and rejects non-positive")
  void configuredDurationControlsTickCount() {
    int[] draws = {0};
    RngPort counting =
        new RngPort() {
          @Override
          public long nextLong() {
            return 0L;
          }

          @Override
          public int nextInt(int originInclusive, int boundExclusive) {
            draws[0]++;
            return 50_000;
          }

          @Override
          public double nextDouble() {
            return 0d;
          }
        };
    assertThat(new MatchSimulator(seed -> counting, 45).simulate(1L))
        .isEqualTo(new MatchSimulationResult(0, 0, false));
    assertThat(draws[0]).isEqualTo(45);
    assertThat(new MatchSimulator(seed -> counting).simulate(1L))
        .isEqualTo(new MatchSimulationResult(0, 0, false));
    assertThat(draws[0]).isEqualTo(135);
    assertThatThrownBy(() -> new MatchSimulator(SeededRng::new, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("SelectionOutcomeResolver maps all 1X2 codes for win/draw/loss/void")
  void resolvesOutcomes() {
    SelectionOutcomeResolver resolver = new SelectionOutcomeResolver();
    MatchSimulationResult homeWin = new MatchSimulationResult(2, 1, false);
    MatchSimulationResult draw = new MatchSimulationResult(1, 1, false);
    MatchSimulationResult awayWin = new MatchSimulationResult(0, 1, false);
    MatchSimulationResult voided = new MatchSimulationResult(1, 0, true);

    assertThat(resolver.resolve("HOME", homeWin)).isEqualTo(SelectionResultValue.WON);
    assertThat(resolver.resolve("DRAW", homeWin)).isEqualTo(SelectionResultValue.LOST);
    assertThat(resolver.resolve("AWAY", homeWin)).isEqualTo(SelectionResultValue.LOST);
    assertThat(resolver.resolve("HOME", draw)).isEqualTo(SelectionResultValue.LOST);
    assertThat(resolver.resolve("DRAW", draw)).isEqualTo(SelectionResultValue.WON);
    assertThat(resolver.resolve("AWAY", draw)).isEqualTo(SelectionResultValue.LOST);
    assertThat(resolver.resolve("HOME", awayWin)).isEqualTo(SelectionResultValue.LOST);
    assertThat(resolver.resolve("DRAW", awayWin)).isEqualTo(SelectionResultValue.LOST);
    assertThat(resolver.resolve("AWAY", awayWin)).isEqualTo(SelectionResultValue.WON);
    assertThat(resolver.resolve("HOME", voided)).isEqualTo(SelectionResultValue.VOID);
    assertThatThrownBy(() -> resolver.resolve("OTHER", homeWin))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new MatchSimulationResult(-1, 0, false))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static final class ScriptedRng implements RngPort {
    private final Deque<Integer> rolls;

    private ScriptedRng(List<Integer> rolls) {
      this.rolls = new ArrayDeque<>(rolls);
    }

    @Override
    public long nextLong() {
      return 0L;
    }

    @Override
    public int nextInt(int originInclusive, int boundExclusive) {
      if (originInclusive >= boundExclusive) {
        throw new IllegalArgumentException("invalid bounds");
      }
      Integer next = rolls.poll();
      return next == null ? 50_000 : next;
    }

    @Override
    public double nextDouble() {
      return 0.0d;
    }
  }
}
