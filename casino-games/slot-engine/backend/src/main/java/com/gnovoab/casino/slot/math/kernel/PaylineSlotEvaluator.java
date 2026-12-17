package com.gnovoab.casino.slot.math.kernel;

import com.gnovoab.casino.slot.math.RngPort;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Production {@code PAYLINES_LEFT_TO_RIGHT} evaluator implementing architecture §11.3 semantics:
 * exact checked {@code long} arithmetic, WILD substitution with deterministic earliest-symbol
 * tie-break, board-count SCATTER awards, ordered steps, and the single {@code maxWinCapInCredits}
 * clamp. Immutable packs are compiled once into an internal plan cache keyed by object identity.
 */
public final class PaylineSlotEvaluator implements SlotEvaluator {

  public static final String MODE = "PAYLINES_LEFT_TO_RIGHT";

  private final IdentityHashMap<MathPack, Plan> plans = new IdentityHashMap<>();

  @Override
  public Evaluation evaluate(MathPack pack, BetContext bet, RngPort rng) {
    long coin = bet.coinValueMinorUnits();
    if (coin <= 0L) {
      throw new IllegalArgumentException("coinValueMinorUnits must be positive");
    }
    Plan plan = planFor(pack);
    long totalBet = Math.multiplyExact(plan.costInCredits, coin);
    return plan.evaluate(coin, totalBet, rng);
  }

  private Plan planFor(MathPack pack) {
    synchronized (plans) {
      Plan cached = plans.get(pack);
      if (cached != null) {
        return cached;
      }
      Plan compiled = Plan.compile(pack);
      plans.put(pack, compiled);
      return compiled;
    }
  }

  private record MatchEntry(int matchCount, long payInCredits) {}

  private static final MatchEntry NO_MATCH = new MatchEntry(0, 0L);

  private static final class CandidatePlan {
    private final int symbolIndex;
    private final MatchEntry[] entries;

    private CandidatePlan(int symbolIndex, MatchEntry[] entries) {
      this.symbolIndex = symbolIndex;
      this.entries = entries;
    }

    private MatchEntry matchForRun(int run) {
      for (MatchEntry entry : entries) {
        if (entry.matchCount() <= run) {
          return entry;
        }
      }
      return NO_MATCH;
    }
  }

  private static final class PaylinePlan {
    private final String id;
    private final int[] rows;

    private PaylinePlan(String id, int[] rows) {
      this.id = id;
      this.rows = rows;
    }
  }

  private static final class Plan {
    private final long costInCredits;
    private final long maxWinCapInCredits;
    private final long maxStepsPerRound;
    private final String[] symbolIds;
    private final boolean[] wildRole;
    private final int[] heights;
    private final int[][] reelStrips;
    private final PaylinePlan[] paylines;
    private final CandidatePlan[] paylineCandidates;
    private final CandidatePlan[] scatterCandidates;

    private Plan(
        long costInCredits,
        long maxWinCapInCredits,
        long maxStepsPerRound,
        String[] symbolIds,
        boolean[] wildRole,
        int[] heights,
        int[][] reelStrips,
        PaylinePlan[] paylines,
        CandidatePlan[] paylineCandidates,
        CandidatePlan[] scatterCandidates) {
      this.costInCredits = costInCredits;
      this.maxWinCapInCredits = maxWinCapInCredits;
      this.maxStepsPerRound = maxStepsPerRound;
      this.symbolIds = symbolIds;
      this.wildRole = wildRole;
      this.heights = heights;
      this.reelStrips = reelStrips;
      this.paylines = paylines;
      this.paylineCandidates = paylineCandidates;
      this.scatterCandidates = scatterCandidates;
    }

    private static Plan compile(MathPack pack) {
      if (!MODE.equals(pack.evaluation().mode())) {
        throw new IllegalArgumentException(
            "unsupported evaluation mode: " + pack.evaluation().mode());
      }
      List<SymbolDef> symbols = pack.symbols();
      String[] symbolIds = new String[symbols.size()];
      boolean[] wildRole = new boolean[symbols.size()];
      Map<String, Integer> symbolIndex = new HashMap<>();
      for (int i = 0; i < symbols.size(); i++) {
        SymbolDef symbol = symbols.get(i);
        symbolIds[i] = symbol.id();
        wildRole[i] = symbol.role() == SymbolRole.WILD;
        symbolIndex.put(symbol.id(), i);
      }

      List<Integer> heightList = pack.board().defaultReelHeights();
      int[] heights = new int[heightList.size()];
      for (int i = 0; i < heights.length; i++) {
        heights[i] = heightList.get(i);
      }

      ReelSet base = pack.baseReelSet();
      int[][] reelStrips = new int[base.reels().size()][];
      for (int reel = 0; reel < reelStrips.length; reel++) {
        List<String> strip = base.reels().get(reel);
        int[] encoded = new int[strip.size()];
        for (int stop = 0; stop < encoded.length; stop++) {
          Integer index = symbolIndex.get(strip.get(stop));
          if (index == null) {
            throw new IllegalArgumentException("unknown symbol in reel strip: " + strip.get(stop));
          }
          encoded[stop] = index;
        }
        reelStrips[reel] = encoded;
      }

      List<CandidatePlan> paylineCandidates = new ArrayList<>();
      List<CandidatePlan> scatterCandidates = new ArrayList<>();
      for (int i = 0; i < symbols.size(); i++) {
        SymbolDef symbol = symbols.get(i);
        PaytableScope scope =
            symbol.role() == SymbolRole.SCATTER ? PaytableScope.SCATTER : PaytableScope.PAYLINE;
        List<MatchEntry> entries = new ArrayList<>();
        for (PaytableEntry entry : pack.paytable()) {
          if (entry.scope() == scope && symbol.id().equals(entry.symbolId())) {
            entries.add(new MatchEntry(entry.matchCount(), entry.payInCredits()));
          }
        }
        if (!entries.isEmpty()) {
          entries.sort(Comparator.comparingInt(MatchEntry::matchCount).reversed());
          CandidatePlan candidate = new CandidatePlan(i, entries.toArray(new MatchEntry[0]));
          if (scope == PaytableScope.SCATTER) {
            scatterCandidates.add(candidate);
          } else {
            paylineCandidates.add(candidate);
          }
        }
      }

      List<PaylineDef> paylineDefs = pack.evaluation().paylines();
      PaylinePlan[] paylines = new PaylinePlan[paylineDefs.size()];
      for (int i = 0; i < paylines.length; i++) {
        PaylineDef def = paylineDefs.get(i);
        int[] rows = new int[def.rows().size()];
        for (int reel = 0; reel < rows.length; reel++) {
          rows[reel] = def.rows().get(reel);
        }
        paylines[i] = new PaylinePlan(def.id(), rows);
      }

      return new Plan(
          pack.evaluation().costInCredits(),
          pack.maxWinCapInCredits(),
          pack.maxStepsPerRound(),
          symbolIds,
          wildRole,
          heights,
          reelStrips,
          paylines,
          paylineCandidates.toArray(new CandidatePlan[0]),
          scatterCandidates.toArray(new CandidatePlan[0]));
    }

    private Evaluation evaluate(long coin, long totalBet, RngPort rng) {
      int reelCount = heights.length;
      int[][] board = new int[reelCount][];
      int[] symbolCounts = new int[symbolIds.length];

      for (int reel = 0; reel < reelCount; reel++) {
        int[] strip = reelStrips[reel];
        int stop = rng.nextInt(strip.length);
        if (stop < 0 || stop >= strip.length) {
          throw new IllegalStateException("RngPort returned a stop outside [0, strip length)");
        }
        int height = heights[reel];
        int[] column = new int[height];
        for (int row = 0; row < height; row++) {
          int index = stop + row;
          if (index >= strip.length) {
            index -= strip.length;
          }
          int symbol = strip[index];
          column[row] = symbol;
          symbolCounts[symbol]++;
        }
        board[reel] = column;
      }

      List<StepEvent.PaylineWin> paylineWins = new ArrayList<>();
      List<String> winningPaylineIds = new ArrayList<>();
      long lineWinsTotal = 0L;
      for (PaylinePlan payline : paylines) {
        long bestPay = -1L;
        int bestSymbol = -1;
        int bestMatchCount = 0;
        for (CandidatePlan candidate : paylineCandidates) {
          int run = 0;
          for (int reel = 0; reel < reelCount; reel++) {
            int symbol = board[reel][payline.rows[reel]];
            if (symbol == candidate.symbolIndex || wildRole[symbol]) {
              run++;
            } else {
              break;
            }
          }
          MatchEntry match = candidate.matchForRun(run);
          if (match.matchCount() > 0 && match.payInCredits > bestPay) {
            bestPay = match.payInCredits;
            bestSymbol = candidate.symbolIndex;
            bestMatchCount = match.matchCount;
          }
        }
        if (bestSymbol >= 0) {
          long lineWin = Math.multiplyExact(bestPay, coin);
          lineWinsTotal = Math.addExact(lineWinsTotal, lineWin);
          paylineWins.add(
              new StepEvent.PaylineWin(payline.id, symbolIds[bestSymbol], bestMatchCount, lineWin));
          winningPaylineIds.add(payline.id);
        }
      }

      long bestScatterPay = -1L;
      int bestScatterSymbol = -1;
      int bestScatterCount = 0;
      for (CandidatePlan candidate : scatterCandidates) {
        int count = symbolCounts[candidate.symbolIndex];
        MatchEntry match = candidate.matchForRun(count);
        if (match.matchCount() > 0 && match.payInCredits > bestScatterPay) {
          bestScatterPay = match.payInCredits;
          bestScatterSymbol = candidate.symbolIndex;
          bestScatterCount = count;
        }
      }

      long scatterWin = 0L;
      StepEvent.ScatterWin scatterStep = null;
      if (bestScatterSymbol >= 0) {
        scatterWin = Math.multiplyExact(bestScatterPay, coin);
        scatterStep =
            new StepEvent.ScatterWin(
                symbolIds[bestScatterSymbol], bestScatterCount, bestScatterPay, scatterWin);
      }

      long rawTotal = Math.addExact(lineWinsTotal, scatterWin);
      long cap = Math.multiplyExact(maxWinCapInCredits, coin);
      long totalWin = Math.min(rawTotal, cap);

      List<List<String>> visibleReels = new ArrayList<>(reelCount);
      for (int reel = 0; reel < reelCount; reel++) {
        int[] column = board[reel];
        List<String> visible = new ArrayList<>(column.length);
        for (int symbol : column) {
          visible.add(symbolIds[symbol]);
        }
        visibleReels.add(visible);
      }

      List<StepEvent> steps = new ArrayList<>();
      steps.add(new StepEvent.SpinLand(visibleReels));
      steps.addAll(paylineWins);
      if (scatterStep != null) {
        steps.add(scatterStep);
      }
      steps.add(new StepEvent.RoundComplete(totalWin));
      if ((long) steps.size() > maxStepsPerRound) {
        throw new IllegalStateException("step count exceeds maxStepsPerRound");
      }
      return new Evaluation(totalBet, totalWin, steps, winningPaylineIds);
    }
  }
}
