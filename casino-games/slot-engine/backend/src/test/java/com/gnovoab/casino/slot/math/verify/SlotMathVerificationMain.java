package com.gnovoab.casino.slot.math.verify;

import com.gnovoab.casino.slot.math.config.EffectiveLimits;
import com.gnovoab.casino.slot.math.config.GameDescriptorLoader;
import com.gnovoab.casino.slot.math.config.LoadedMathPack;
import com.gnovoab.casino.slot.math.config.MathArtifactPaths;
import com.gnovoab.casino.slot.math.config.MathPackLoader;
import com.gnovoab.casino.slot.math.config.MathValidationException;
import com.gnovoab.casino.slot.math.config.MathValidator;
import com.gnovoab.casino.slot.math.config.VerificationReport;
import com.gnovoab.casino.slot.math.config.VerificationReportLoader;
import com.gnovoab.casino.slot.math.config.VerificationReportWriter;
import com.gnovoab.casino.slot.math.kernel.GameDescriptor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.stream.Stream;

/**
 * Entry point for the cacheable {@code verifySlotMath} Gradle task. Computes candidate reports
 * under an output directory and compares them byte-for-byte with the committed classpath reports;
 * an edited immutable pack without a SemVer bump is rejected rather than silently re-certified.
 */
public final class SlotMathVerificationMain {

  private SlotMathVerificationMain() {}

  public static void main(String[] args) {
    Path gamesDir = null;
    Path mathDir = null;
    Path verificationDir = null;
    Path committedVerificationDir = null;
    long seed = SlotMathVerifier.DEFAULT_SEED;
    long spinCount = SlotMathVerifier.DEFAULT_SPIN_COUNT;
    int shardCount = SlotMathVerifier.DEFAULT_SHARD_COUNT;
    boolean allowNewReport = false;
    for (int i = 0; i < args.length; i++) {
      String arg = args[i];
      if ("--games-dir".equals(arg)) {
        gamesDir = Path.of(requireValue(args, ++i, arg));
      } else if ("--math-dir".equals(arg)) {
        mathDir = Path.of(requireValue(args, ++i, arg));
      } else if ("--verification-dir".equals(arg)) {
        verificationDir = Path.of(requireValue(args, ++i, arg));
      } else if ("--committed-verification-dir".equals(arg)) {
        committedVerificationDir = Path.of(requireValue(args, ++i, arg));
      } else if ("--seed".equals(arg)) {
        seed = Long.parseLong(requireValue(args, ++i, arg));
      } else if ("--spin-count".equals(arg)) {
        spinCount = Long.parseLong(requireValue(args, ++i, arg));
      } else if ("--shard-count".equals(arg)) {
        shardCount = Integer.parseInt(requireValue(args, ++i, arg));
      } else if ("--allow-new-report".equals(arg)) {
        allowNewReport = true;
      } else {
        throw new IllegalArgumentException("Unknown argument: " + arg);
      }
    }
    if (gamesDir == null || mathDir == null || verificationDir == null) {
      throw new IllegalArgumentException(
          "Required args: --games-dir <dir> --math-dir <dir> --verification-dir <dir>");
    }
    if (committedVerificationDir == null) {
      committedVerificationDir = verificationDir;
    }
    run(
        gamesDir,
        mathDir,
        verificationDir,
        committedVerificationDir,
        seed,
        spinCount,
        shardCount,
        allowNewReport);
  }

  private static String requireValue(String[] args, int index, String flag) {
    if (index >= args.length) {
      throw new IllegalArgumentException("Missing value for " + flag);
    }
    return args[index];
  }

  /** Backwards-compatible overload: committed and output report directories are the same. */
  public static List<Path> run(
      Path gamesDir,
      Path mathDir,
      Path verificationDir,
      long seed,
      long spinCount,
      int shardCount) {
    return run(
        gamesDir, mathDir, verificationDir, verificationDir, seed, spinCount, shardCount, false);
  }

  /**
   * Production verification entry point. Writes candidate reports to {@code outputVerificationDir}
   * and compares them against the committed reports in {@code committedVerificationDir}. If a
   * committed report exists for a pack, its {@code mathHash} must match the loaded pack and the
   * regenerated report must be byte-identical; otherwise verification fails without overwriting the
   * committed artifact. If no committed report exists, {@code allowNewReport} must be explicitly
   * true (opt-in for a brand-new SemVer) to write a candidate into the output directory.
   */
  public static List<Path> run(
      Path gamesDir,
      Path mathDir,
      Path outputVerificationDir,
      Path committedVerificationDir,
      long seed,
      long spinCount,
      int shardCount,
      boolean allowNewReport) {
    return runInternal(
        gamesDir,
        mathDir,
        outputVerificationDir,
        committedVerificationDir,
        seed,
        spinCount,
        shardCount,
        allowNewReport,
        SlotMathVerifier.MIN_SPINS);
  }

  /**
   * Package-private deterministic test hook: same pipeline with an explicit spin-count floor so
   * tests can generate byte-reproducible reports with a small fixed spin count without running the
   * 10M-spin production run inside {@code ./gradlew check}.
   */
  static List<Path> run(
      Path gamesDir,
      Path mathDir,
      Path outputVerificationDir,
      Path committedVerificationDir,
      long seed,
      long spinCount,
      int shardCount,
      boolean allowNewReport,
      long minimumSpinCount) {
    return runInternal(
        gamesDir,
        mathDir,
        outputVerificationDir,
        committedVerificationDir,
        seed,
        spinCount,
        shardCount,
        allowNewReport,
        minimumSpinCount);
  }

  static List<Path> runForTest(
      Path gamesDir,
      Path mathDir,
      Path outputVerificationDir,
      Path committedVerificationDir,
      long seed,
      long spinCount,
      int shardCount,
      boolean allowNewReport,
      long minimumSpinCount) {
    return run(
        gamesDir,
        mathDir,
        outputVerificationDir,
        committedVerificationDir,
        seed,
        spinCount,
        shardCount,
        allowNewReport,
        minimumSpinCount);
  }

  private static List<Path> runInternal(
      Path gamesDir,
      Path mathDir,
      Path outputVerificationDir,
      Path committedVerificationDir,
      long seed,
      long spinCount,
      int shardCount,
      boolean allowNewReport,
      long minimumSpinCount) {
    List<Path> descriptors = listJson(gamesDir);
    if (descriptors.isEmpty()) {
      throw new IllegalStateException("No Game Descriptor JSON files found in " + gamesDir);
    }
    EffectiveLimits limits = EffectiveLimits.adrDefaults();
    List<Path> written = new ArrayList<>();
    for (Path descriptorPath : descriptors) {
      String descriptorFile = descriptorPath.getFileName().toString();
      String descriptorSource = MathArtifactPaths.logicalPath("slots/games", descriptorFile);
      GameDescriptor descriptor;
      try {
        descriptor =
            GameDescriptorLoader.parse(
                readBytes(descriptorPath, descriptorSource), descriptorSource);
      } catch (RuntimeException ex) {
        throw withSource(ex, descriptorSource);
      }
      // Validate all descriptor identifiers/formats before using any of them to construct paths.
      MathValidator.validateDescriptorBasics(descriptor, descriptorSource);
      if (!descriptorFile.equals(descriptor.gameId() + ".json")) {
        throw new MathValidationException(
            descriptorSource,
            "$.gameId",
            "gameId '"
                + descriptor.gameId()
                + "' must match descriptor filename '"
                + descriptorFile
                + "'");
      }
      String modelId = descriptor.mathModelRef().mathModelId();
      String version = descriptor.mathModelRef().activeVersion();
      String packSource = MathArtifactPaths.logicalPath("slots/math", modelId, version + ".json");
      Path packPath = MathArtifactPaths.resolveWithin(mathDir, modelId, version + ".json");
      if (!Files.isRegularFile(packPath)) {
        throw new MathValidationException(
            packSource, "$", "missing Math Pack referenced by " + descriptorSource);
      }
      LoadedMathPack loadedPack;
      try {
        loadedPack = MathPackLoader.parse(readBytes(packPath, packSource), packSource);
      } catch (RuntimeException ex) {
        throw withSource(ex, packSource);
      }
      MathValidator.validateWithoutReport(descriptor, descriptorSource, loadedPack, limits);

      String reportSource =
          MathArtifactPaths.logicalPath("slots/verification", modelId, version + ".json");
      Path committedReportPath =
          MathArtifactPaths.resolveWithin(committedVerificationDir, modelId, version + ".json");
      VerificationReport committedReport = null;
      if (Files.isRegularFile(committedReportPath)) {
        byte[] committedBytes = readBytes(committedReportPath, reportSource);
        committedReport = VerificationReportLoader.parse(committedBytes, reportSource);
        if (!modelId.equals(committedReport.mathModelId())) {
          throw new MathValidationException(
              reportSource,
              "$.mathModelId",
              "committed verification report mathModelId '"
                  + committedReport.mathModelId()
                  + "' does not match '"
                  + modelId
                  + "'");
        }
        if (!version.equals(committedReport.mathVersion())) {
          throw new MathValidationException(
              reportSource,
              "$.mathVersion",
              "committed verification report mathVersion '"
                  + committedReport.mathVersion()
                  + "' does not match '"
                  + version
                  + "'");
        }
        if (!loadedPack.mathHash().equals(committedReport.mathHash())) {
          throw new MathValidationException(
              reportSource,
              "$.mathHash",
              "committed verification report mathHash '"
                  + committedReport.mathHash()
                  + "' does not match loaded Math Pack '"
                  + loadedPack.mathHash()
                  + "'; immutable pack edits require a SemVer version bump and re-certification");
        }
      } else if (!allowNewReport) {
        throw new MathValidationException(
            reportSource,
            "$",
            "missing committed verification report; immutable packs must be certified before"
                + " commit (use --allow-new-report / -Pslot.math.verify.allowNewReport=true only"
                + " to generate a candidate for a new SemVer)");
      }

      Optional<SlotMathVerifier.ExactResult> exact =
          SlotMathVerifier.exactResult(loadedPack.pack());
      SlotMathVerifier.MonteCarloResult mc =
          SlotMathVerifier.monteCarlo(loadedPack.pack(), seed, spinCount, shardCount);
      SlotMathVerifier.requirePassingResults(loadedPack, exact, mc, spinCount, minimumSpinCount);

      String mode =
          exact.isPresent()
              ? VerificationReport.MODE_EXACT_AND_MC
              : VerificationReport.MODE_MC_ONLY;
      VerificationReport report =
          new VerificationReport(
              loadedPack.pack().mathModelId(),
              loadedPack.pack().version(),
              loadedPack.mathHash(),
              mode,
              seed,
              spinCount,
              shardCount,
              exact.isPresent() ? OptionalDouble.of(exact.get().rtpBps()) : OptionalDouble.empty(),
              mc.observedRtp(),
              mc.stdDev(),
              mc.hitFreq(),
              mc.maxObservedWinCredits(),
              mc.ci95Low(),
              mc.ci95High(),
              "PASSED");
      MathValidator.validateFull(
          descriptor, descriptorSource, loadedPack, report, reportSource, limits, minimumSpinCount);
      if (committedReport != null) {
        MathValidator.validateFull(
            descriptor,
            descriptorSource,
            loadedPack,
            committedReport,
            reportSource,
            limits,
            minimumSpinCount);
        byte[] regeneratedBytes =
            VerificationReportWriter.toJson(report).getBytes(StandardCharsets.UTF_8);
        byte[] committedBytes = readBytes(committedReportPath, reportSource);
        if (!Arrays.equals(regeneratedBytes, committedBytes)) {
          throw new MathValidationException(
              reportSource,
              "$",
              "regenerated verification report differs from committed report; existing"
                  + " certification for "
                  + modelId
                  + " v"
                  + version
                  + " is immutable (bump SemVer or explicitly re-certify)");
        }
      }
      Path reportPath =
          MathArtifactPaths.resolveWithin(outputVerificationDir, modelId, version + ".json");
      VerificationReportWriter.write(report, reportPath);
      written.add(reportPath);

      System.out.println(
          "verifySlotMath: "
              + modelId
              + " v"
              + version
              + " hash="
              + loadedPack.mathHash()
              + (exact.isPresent()
                  ? " exactRtpBps="
                      + exact.get().rtpBps()
                      + " combinations="
                      + exact.get().combinations()
                  : "")
              + " observedRtp="
              + mc.observedRtp()
              + " ci95=["
              + mc.ci95Low()
              + ", "
              + mc.ci95High()
              + "]"
              + " maxObservedWinCredits="
              + mc.maxObservedWinCredits()
              + " report="
              + reportPath
              + (committedReport == null
                  ? " (new candidate; commit before release)"
                  : " (matches committed)"));
    }
    return written;
  }

  private static List<Path> listJson(Path directory) {
    if (!Files.isDirectory(directory)) {
      throw new IllegalStateException("Directory does not exist: " + directory);
    }
    try (Stream<Path> stream = Files.list(directory)) {
      return stream
          .filter(Files::isRegularFile)
          .filter(path -> path.getFileName().toString().endsWith(".json"))
          .sorted(Comparator.comparing(path -> path.getFileName().toString()))
          .toList();
    } catch (IOException ex) {
      throw new IllegalStateException("Unable to list " + directory, ex);
    }
  }

  private static byte[] readBytes(Path path, String source) {
    try {
      return Files.readAllBytes(path);
    } catch (IOException ex) {
      throw new MathValidationException(
          source, "$", "unable to read file: " + String.valueOf(ex.getMessage()), ex);
    }
  }

  private static RuntimeException withSource(RuntimeException ex, String source) {
    if (ex instanceof MathValidationException) {
      return ex;
    }
    return new MathValidationException(source, "$", String.valueOf(ex.getMessage()), ex);
  }
}
