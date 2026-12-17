package com.gnovoab.casino.slot.math.verify;

import com.gnovoab.casino.slot.math.config.EffectiveLimits;
import com.gnovoab.casino.slot.math.config.LoadedMathPack;
import com.gnovoab.casino.slot.math.config.VerificationReport;
import com.gnovoab.casino.slot.math.kernel.BetContext;
import com.gnovoab.casino.slot.math.kernel.Evaluation;
import com.gnovoab.casino.slot.math.kernel.MathPack;
import com.gnovoab.casino.slot.math.kernel.PaylineSlotEvaluator;
import com.gnovoab.casino.slot.math.kernel.ReelSet;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * Exact combinatorial proof + deterministic sharded Monte Carlo against the production evaluator.
 */
public final class SlotMathVerifier {

  public static final long DEFAULT_SEED = 2026121701L;
  public static final long DEFAULT_SPIN_COUNT = 10_000_000L;
  public static final int DEFAULT_SHARD_COUNT = 8;
  public static final long EXACT_COMBINATION_LIMIT = 10_000_000L;
  public static final long MIN_SPINS = 10_000_000L;
  public static final String MODE_EXACT_AND_MC = VerificationReport.MODE_EXACT_AND_MC;
  public static final String MODE_MC_ONLY = VerificationReport.MODE_MC_ONLY;

  private static final double Z_95 = 1.96;

  private SlotMathVerifier() {}

  public record ExactResult(
      long combinations,
      long totalWinCredits,
      long hitCount,
      long maxWinCredits,
      double rtpBps,
      double hitFreq,
      double stdDev) {}

  public record MonteCarloResult(
      double observedRtp,
      double stdDev,
      double hitFreq,
      long maxObservedWinCredits,
      double ci95Low,
      double ci95High) {}

  private record ShardResult(long sumWinCredits, double sumSquares, long hitCount, long maxWin) {}

  /** Runs the exact proof when the finite stop space is at most 10,000,000 combinations. */
  public static Optional<ExactResult> exactResult(MathPack pack) {
    ReelSet base = pack.baseReelSet();
    int reelCount = base.reels().size();
    int[] lengths = new int[reelCount];
    long combinations = 1L;
    for (int reel = 0; reel < reelCount; reel++) {
      int length = base.reels().get(reel).size();
      lengths[reel] = length;
      try {
        combinations = Math.multiplyExact(combinations, (long) length);
      } catch (ArithmeticException ex) {
        return Optional.empty();
      }
      if (combinations > EXACT_COMBINATION_LIMIT) {
        return Optional.empty();
      }
    }

    PaylineSlotEvaluator evaluator = new PaylineSlotEvaluator();
    BetContext bet = new BetContext(1L);
    int[] stops = new int[reelCount];
    long sumWin = 0L;
    double sumSquares = 0.0;
    long hitCount = 0L;
    long maxWin = 0L;
    for (long combo = 0L; combo < combinations; combo++) {
      FixedStopRng rng = new FixedStopRng(stops);
      Evaluation evaluation = evaluator.evaluate(pack, bet, rng);
      if (rng.consumed() != reelCount) {
        throw new IllegalStateException("evaluator did not consume one draw per reel");
      }
      long win = evaluation.totalWinMinorUnits();
      sumWin = Math.addExact(sumWin, win);
      sumSquares += (double) win * (double) win;
      if (win > 0L) {
        hitCount++;
      }
      if (win > maxWin) {
        maxWin = win;
      }
      for (int reel = reelCount - 1; reel >= 0; reel--) {
        stops[reel]++;
        if (stops[reel] < lengths[reel]) {
          break;
        }
        stops[reel] = 0;
      }
    }
    double mean = (double) sumWin / (double) combinations;
    double variance = sumSquares / (double) combinations - mean * mean;
    double stdDev = Math.sqrt(Math.max(0.0, variance));
    double rtpBps =
        (double) sumWin * 10_000.0 / ((double) combinations * pack.evaluation().costInCredits());
    double hitFreq = (double) hitCount / (double) combinations;
    return Optional.of(
        new ExactResult(combinations, sumWin, hitCount, maxWin, rtpBps, hitFreq, stdDev));
  }

  /** Deterministic sharded Monte Carlo; shard results are reduced in shard-index order. */
  public static MonteCarloResult monteCarlo(
      MathPack pack, long seed, long spinCount, int shardCount) {
    if (spinCount <= 0L) {
      throw new IllegalArgumentException("spinCount must be positive");
    }
    if (shardCount <= 0 || (long) shardCount > spinCount) {
      throw new IllegalArgumentException("shardCount must be within [1, spinCount]");
    }
    long baseSpins = spinCount / shardCount;
    long remainder = spinCount % shardCount;
    ShardResult[] shards =
        IntStream.range(0, shardCount)
            .parallel()
            .mapToObj(shardIndex -> {
              long spins = baseSpins + (shardIndex < remainder ? 1L : 0L);
              return runShard(pack, seed, shardIndex, spins);
            })
            .toArray(ShardResult[]::new);

    long totalWin = 0L;
    double totalSquares = 0.0;
    long totalHits = 0L;
    long maxWin = 0L;
    for (ShardResult shard : shards) {
      totalWin = Math.addExact(totalWin, shard.sumWinCredits());
      totalSquares += shard.sumSquares();
      totalHits = Math.addExact(totalHits, shard.hitCount());
      if (shard.maxWin() > maxWin) {
        maxWin = shard.maxWin();
      }
    }
    double cost = (double) pack.evaluation().costInCredits();
    double meanWin = (double) totalWin / (double) spinCount;
    double variance = totalSquares / (double) spinCount - meanWin * meanWin;
    double stdDev = Math.sqrt(Math.max(0.0, variance));
    double observedRtp = (double) totalWin / ((double) spinCount * cost);
    double hitFreq = (double) totalHits / (double) spinCount;
    double stdErrRtp = stdDev / (Math.sqrt((double) spinCount) * cost);
    double margin = Z_95 * stdErrRtp;
    return new MonteCarloResult(
        observedRtp, stdDev, hitFreq, maxWin, observedRtp - margin, observedRtp + margin);
  }

  private static ShardResult runShard(MathPack pack, long rootSeed, int shardIndex, long spins) {
    PaylineSlotEvaluator evaluator = new PaylineSlotEvaluator();
    BetContext bet = new BetContext(1L);
    DeterministicRngAdapter rng =
        new DeterministicRngAdapter(DeterministicRngAdapter.shardSeed(rootSeed, shardIndex));
    long sumWin = 0L;
    double sumSquares = 0.0;
    long hitCount = 0L;
    long maxWin = 0L;
    for (long spin = 0L; spin < spins; spin++) {
      Evaluation evaluation = evaluator.evaluate(pack, bet, rng);
      long win = evaluation.totalWinMinorUnits();
      sumWin = Math.addExact(sumWin, win);
      sumSquares += (double) win * (double) win;
      if (win > 0L) {
        hitCount++;
      }
      if (win > maxWin) {
        maxWin = win;
      }
    }
    return new ShardResult(sumWin, sumSquares, hitCount, maxWin);
  }

  /** Validates the pass thresholds required before a report may be written. */
  public static void requirePassingResults(
      LoadedMathPack loadedPack, Optional<ExactResult> exact, MonteCarloResult mc, long spinCount) {
    requirePassingResults(loadedPack, exact, mc, spinCount, MIN_SPINS);
  }

  /** Same pass checks with an explicit spin-count floor for deterministic runner tests. */
  public static void requirePassingResults(
      LoadedMathPack loadedPack,
      Optional<ExactResult> exact,
      MonteCarloResult mc,
      long spinCount,
      long minimumSpinCount) {
    MathPack pack = loadedPack.pack();
    if (spinCount < minimumSpinCount) {
      throw new IllegalStateException(
          "verification requires at least " + minimumSpinCount + " spins, got " + spinCount);
    }
    if (exact.isPresent()) {
      ExactResult exactResult = exact.get();
      if (Math.abs(exactResult.rtpBps() - pack.targetRtpBps()) > 5.0) {
        throw new IllegalStateException(
            "exact RTP "
                + exactResult.rtpBps()
                + " bps is outside ±5 bps of targetRtpBps "
                + pack.targetRtpBps());
      }
      if (exactResult.maxWinCredits() > pack.maxWinCapInCredits()) {
        throw new IllegalStateException("exact max win exceeds maxWinCapInCredits");
      }
    }
    double reference = exact.map(e -> e.rtpBps() / 10_000.0).orElse(pack.targetRtpBps() / 10_000.0);
    if (reference < mc.ci95Low() || reference > mc.ci95High()) {
      throw new IllegalStateException(
          "observed RTP 95% confidence interval ["
              + mc.ci95Low()
              + ", "
              + mc.ci95High()
              + "] does not contain "
              + reference);
    }
    if (mc.maxObservedWinCredits() > pack.maxWinCapInCredits()) {
      throw new IllegalStateException("observed max win exceeds maxWinCapInCredits");
    }
  }

  /** Convenience: effective ADR defaults used by the verification task. */
  public static EffectiveLimits defaultLimits() {
    return EffectiveLimits.adrDefaults();
  }
}
