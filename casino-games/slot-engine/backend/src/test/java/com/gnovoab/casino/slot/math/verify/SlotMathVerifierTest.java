package com.gnovoab.casino.slot.math.verify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.math.config.LoadedMathPack;
import com.gnovoab.casino.slot.math.config.MathPackLoader;
import com.gnovoab.casino.slot.math.config.MathValidator;
import com.gnovoab.casino.slot.math.config.VerificationReport;
import com.gnovoab.casino.slot.math.config.VerificationReportLoader;
import com.gnovoab.casino.slot.math.kernel.MathPack;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SlotMathVerifier — exact proof, deterministic sharded MC, smoke & report parity")
class SlotMathVerifierTest {

  private static final String PACK_RESOURCE = "slots/math/classic-3reel/1.0.0.json";
  private static final String DESCRIPTOR_RESOURCE = "slots/games/classic-3reel.json";
  private static final String REPORT_RESOURCE = "slots/verification/classic-3reel/1.0.0.json";

  private static double testHitFreq = 0.29;

  private static byte[] resource(String path) {
    try (InputStream stream =
        SlotMathVerifierTest.class.getClassLoader().getResourceAsStream(path)) {
      if (stream == null) {
        throw new IllegalStateException("Missing test resource " + path);
      }
      return stream.readAllBytes();
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
  }

  private static LoadedMathPack loadedPack() {
    return MathPackLoader.parse(resource(PACK_RESOURCE), PACK_RESOURCE);
  }

  @Test
  @DisplayName("Exact combinatorial proof matches certified classic-3reel numbers")
  void exactProofMatchesCertifiedNumbers() {
    MathPack pack = loadedPack().pack();
    Optional<SlotMathVerifier.ExactResult> result = SlotMathVerifier.exactResult(pack);
    assertThat(result).isPresent();
    SlotMathVerifier.ExactResult exact = result.orElseThrow();
    assertThat(exact.combinations()).isEqualTo(32_768L);
    assertThat(exact.totalWinCredits()).isEqualTo(157_245L);
    assertThat(exact.hitCount()).isEqualTo(9_505L);
    assertThat(exact.maxWinCredits()).isEqualTo(500L);
    assertThat(exact.rtpBps()).isEqualTo(9_597.47314453125);
    assertThat(exact.hitFreq()).isEqualTo(9_505.0 / 32_768.0);
    assertThat(exact.stdDev())
        .isCloseTo(22.835763547392546, org.assertj.core.data.Offset.offset(1e-9));
  }

  @Test
  @DisplayName("Same (seed, shardCount) produces byte-identical Monte Carlo metrics")
  void monteCarloIsDeterministic() {
    MathPack pack = loadedPack().pack();
    SlotMathVerifier.MonteCarloResult first =
        SlotMathVerifier.monteCarlo(pack, 123456789L, 200_000L, 4);
    SlotMathVerifier.MonteCarloResult second =
        SlotMathVerifier.monteCarlo(pack, 123456789L, 200_000L, 4);
    assertThat(first).isEqualTo(second);
    assertThat(first.maxObservedWinCredits()).isLessThanOrEqualTo(500L);
    assertThat(first.observedRtp()).isBetween(0.9, 1.01);
    assertThat(first.hitFreq()).isBetween(0.0, 1.0);
    testHitFreq = first.hitFreq();
    assertThat(first.stdDev()).isPositive();
    assertThat(first.ci95Low()).isLessThanOrEqualTo(first.observedRtp());
    assertThat(first.ci95High()).isGreaterThanOrEqualTo(first.observedRtp());
  }

  @Test
  @DisplayName(
      "Fast seeded smoke simulation completes in well under a second and passes pass-checks")
  void fastSeededSmoke() {
    MathPack pack = loadedPack().pack();
    SlotMathVerifier.MonteCarloResult smoke =
        SlotMathVerifier.monteCarlo(
            pack, SlotMathVerifier.DEFAULT_SEED, 100_000L, SlotMathVerifier.DEFAULT_SHARD_COUNT);
    assertThat(smoke.maxObservedWinCredits()).isLessThanOrEqualTo(pack.maxWinCapInCredits());
    assertThat(smoke.observedRtp()).isBetween(0.9, 1.01);
    SlotMathVerifier.ExactResult exact = SlotMathVerifier.exactResult(pack).orElseThrow();
    assertThat(smoke.observedRtp())
        .isCloseTo(0.959747314453125, org.assertj.core.data.Offset.offset(0.05));
    assertThat(exact.maxWinCredits()).isLessThanOrEqualTo(pack.maxWinCapInCredits());
  }

  @Test
  @DisplayName("Monte Carlo rejects invalid spin/shard counts")
  void monteCarloValidatesInputs() {
    MathPack pack = loadedPack().pack();
    assertThatThrownBy(() -> SlotMathVerifier.monteCarlo(pack, 1L, 0L, 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> SlotMathVerifier.monteCarlo(pack, 1L, 100L, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> SlotMathVerifier.monteCarlo(pack, 1L, 10L, 11))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("Pass checks reject sub-minimum spin counts and CI/tolerance failures")
  void passChecksRejectInvalidResults() {
    LoadedMathPack loaded = loadedPack();
    MathPack pack = loaded.pack();
    SlotMathVerifier.ExactResult exact = SlotMathVerifier.exactResult(pack).orElseThrow();
    SlotMathVerifier.MonteCarloResult mc = SlotMathVerifier.monteCarlo(pack, 42L, 100_000L, 2);
    assertThatThrownBy(() ->
            SlotMathVerifier.requirePassingResults(
                loaded, Optional.of(exact), mc, SlotMathVerifier.MIN_SPINS - 1L))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("at least");

    SlotMathVerifier.ExactResult badExact =
        new SlotMathVerifier.ExactResult(1, 1, 1, 1, 9_000.0, 0.1, 1.0);
    assertThatThrownBy(() ->
            SlotMathVerifier.requirePassingResults(
                loaded, Optional.of(badExact), mc, SlotMathVerifier.MIN_SPINS))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("outside ±5 bps");
    SlotMathVerifier.ExactResult badMax =
        new SlotMathVerifier.ExactResult(1, 1, 1, 501, exact.rtpBps(), exact.hitFreq(), 1.0);
    assertThatThrownBy(() ->
            SlotMathVerifier.requirePassingResults(
                loaded, Optional.of(badMax), mc, SlotMathVerifier.MIN_SPINS))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("exact max win");
    SlotMathVerifier.MonteCarloResult badCi =
        new SlotMathVerifier.MonteCarloResult(0.5, 1.0, 0.1, 500, 0.49, 0.51);
    assertThatThrownBy(() ->
            SlotMathVerifier.requirePassingResults(
                loaded, Optional.of(exact), badCi, SlotMathVerifier.MIN_SPINS))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("confidence interval");
    double reference = exact.rtpBps() / 10_000.0;
    SlotMathVerifier.MonteCarloResult passingMc =
        new SlotMathVerifier.MonteCarloResult(
            reference, 1.0, testHitFreq, 500, reference - 0.01, reference + 0.01);
    SlotMathVerifier.requirePassingResults(
        loaded, Optional.of(exact), passingMc, SlotMathVerifier.MIN_SPINS);
    SlotMathVerifier.MonteCarloResult badWin =
        new SlotMathVerifier.MonteCarloResult(
            reference, 1.0, testHitFreq, 501, reference - 0.01, reference + 0.01);
    assertThatThrownBy(() ->
            SlotMathVerifier.requirePassingResults(
                loaded, Optional.of(exact), badWin, SlotMathVerifier.MIN_SPINS))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("max win");
  }

  @Test
  @DisplayName("Committed verification report passes full gate-8 parity validation")
  void committedReportParity() {
    var descriptor =
        com.gnovoab.casino.slot.math.config.GameDescriptorLoader.parse(
            resource(DESCRIPTOR_RESOURCE), DESCRIPTOR_RESOURCE);
    LoadedMathPack loaded = loadedPack();
    VerificationReport report =
        VerificationReportLoader.parse(resource(REPORT_RESOURCE), REPORT_RESOURCE);
    MathValidator.validateFull(
        descriptor,
        DESCRIPTOR_RESOURCE,
        loaded,
        report,
        REPORT_RESOURCE,
        com.gnovoab.casino.slot.math.config.EffectiveLimits.adrDefaults());
    assertThat(report.mathHash()).isEqualTo(loaded.mathHash());
    assertThat(report.exactRtpBps()).hasValue(9_597.47314453125);
    assertThat(report.status()).isEqualTo("PASSED");
    assertThat(report.seed()).isEqualTo(SlotMathVerifier.DEFAULT_SEED);
    assertThat(report.spinCount()).isEqualTo(SlotMathVerifier.DEFAULT_SPIN_COUNT);
    assertThat(report.shardCount()).isEqualTo(SlotMathVerifier.DEFAULT_SHARD_COUNT);
  }

  @Test
  @DisplayName(
      "Deterministic RngPort and FixedStopRng validate bounds and derive distinct shard seeds")
  void deterministicAdapters() {
    DeterministicRngAdapter rng = new DeterministicRngAdapter(99L);
    for (int i = 0; i < 200; i++) {
      assertThat(rng.nextInt(37)).isBetween(0, 36);
    }
    assertThatThrownBy(() -> rng.nextInt(0)).isInstanceOf(IllegalArgumentException.class);
    assertThat(DeterministicRngAdapter.shardSeed(1L, 0))
        .isNotEqualTo(DeterministicRngAdapter.shardSeed(1L, 1));
    assertThat(DeterministicRngAdapter.shardSeed(1L, 0))
        .isEqualTo(DeterministicRngAdapter.shardSeed(1L, 0));

    FixedStopRng fixed = new FixedStopRng(1, 2);
    assertThat(fixed.nextInt(4)).isEqualTo(1);
    assertThat(fixed.nextInt(4)).isEqualTo(2);
    assertThat(fixed.consumed()).isEqualTo(2);
    assertThatThrownBy(() -> fixed.nextInt(4))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("exhausted");
    assertThatThrownBy(() -> new FixedStopRng(4).nextInt(4))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("outside");
    assertThatThrownBy(() -> new FixedStopRng(0).nextInt(0))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
