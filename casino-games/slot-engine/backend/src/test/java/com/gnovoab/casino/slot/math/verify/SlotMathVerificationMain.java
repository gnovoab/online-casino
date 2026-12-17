package com.gnovoab.casino.slot.math.verify;

import com.gnovoab.casino.slot.math.config.EffectiveLimits;
import com.gnovoab.casino.slot.math.config.GameDescriptorLoader;
import com.gnovoab.casino.slot.math.config.LoadedMathPack;
import com.gnovoab.casino.slot.math.config.MathPackLoader;
import com.gnovoab.casino.slot.math.config.MathValidationException;
import com.gnovoab.casino.slot.math.config.MathValidator;
import com.gnovoab.casino.slot.math.config.VerificationReport;
import com.gnovoab.casino.slot.math.config.VerificationReportWriter;
import com.gnovoab.casino.slot.math.kernel.GameDescriptor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.stream.Stream;

/** Entry point for the cacheable {@code verifySlotMath} Gradle task. */
public final class SlotMathVerificationMain {

  private SlotMathVerificationMain() {}

  public static void main(String[] args) {
    Path gamesDir = null;
    Path mathDir = null;
    Path verificationDir = null;
    long seed = SlotMathVerifier.DEFAULT_SEED;
    long spinCount = SlotMathVerifier.DEFAULT_SPIN_COUNT;
    int shardCount = SlotMathVerifier.DEFAULT_SHARD_COUNT;
    for (int i = 0; i < args.length; i++) {
      String arg = args[i];
      if ("--games-dir".equals(arg)) {
        gamesDir = Path.of(requireValue(args, ++i, arg));
      } else if ("--math-dir".equals(arg)) {
        mathDir = Path.of(requireValue(args, ++i, arg));
      } else if ("--verification-dir".equals(arg)) {
        verificationDir = Path.of(requireValue(args, ++i, arg));
      } else if ("--seed".equals(arg)) {
        seed = Long.parseLong(requireValue(args, ++i, arg));
      } else if ("--spin-count".equals(arg)) {
        spinCount = Long.parseLong(requireValue(args, ++i, arg));
      } else if ("--shard-count".equals(arg)) {
        shardCount = Integer.parseInt(requireValue(args, ++i, arg));
      } else {
        throw new IllegalArgumentException("Unknown argument: " + arg);
      }
    }
    if (gamesDir == null || mathDir == null || verificationDir == null) {
      throw new IllegalArgumentException(
          "Required args: --games-dir <dir> --math-dir <dir> --verification-dir <dir>");
    }
    run(gamesDir, mathDir, verificationDir, seed, spinCount, shardCount);
  }

  private static String requireValue(String[] args, int index, String flag) {
    if (index >= args.length) {
      throw new IllegalArgumentException("Missing value for " + flag);
    }
    return args[index];
  }

  public static List<Path> run(
      Path gamesDir,
      Path mathDir,
      Path verificationDir,
      long seed,
      long spinCount,
      int shardCount) {
    List<Path> descriptors = listJson(gamesDir);
    if (descriptors.isEmpty()) {
      throw new IllegalStateException("No Game Descriptor JSON files found in " + gamesDir);
    }
    EffectiveLimits limits = EffectiveLimits.adrDefaults();
    List<Path> written = new ArrayList<>();
    for (Path descriptorPath : descriptors) {
      String descriptorFile = descriptorPath.getFileName().toString();
      String descriptorSource = "slots/games/" + descriptorFile;
      GameDescriptor descriptor;
      try {
        descriptor =
            GameDescriptorLoader.parse(
                readBytes(descriptorPath, descriptorSource), descriptorSource);
      } catch (RuntimeException ex) {
        throw withSource(ex, descriptorSource);
      }
      String modelId = descriptor.mathModelRef().mathModelId();
      String version = descriptor.mathModelRef().activeVersion();
      Path packPath = mathDir.resolve(modelId).resolve(version + ".json");
      if (!Files.isRegularFile(packPath)) {
        throw new MathValidationException(
            "slots/math/" + modelId + "/" + version + ".json",
            "$",
            "missing Math Pack referenced by " + descriptorSource);
      }
      String packSource = "slots/math/" + modelId + "/" + version + ".json";
      LoadedMathPack loadedPack;
      try {
        loadedPack = MathPackLoader.parse(readBytes(packPath, packSource), packSource);
      } catch (RuntimeException ex) {
        throw withSource(ex, packSource);
      }
      MathValidator.validateWithoutReport(descriptor, descriptorSource, loadedPack, limits);

      Optional<SlotMathVerifier.ExactResult> exact =
          SlotMathVerifier.exactResult(loadedPack.pack());
      SlotMathVerifier.MonteCarloResult mc =
          SlotMathVerifier.monteCarlo(loadedPack.pack(), seed, spinCount, shardCount);
      SlotMathVerifier.requirePassingResults(loadedPack, exact, mc, spinCount);

      String mode =
          exact.isPresent() ? SlotMathVerifier.MODE_EXACT_AND_MC : SlotMathVerifier.MODE_MC_ONLY;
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
      String reportSource = "slots/verification/" + modelId + "/" + version + ".json";
      MathValidator.validateFull(
          descriptor, descriptorSource, loadedPack, report, reportSource, limits);
      Path reportPath = verificationDir.resolve(modelId).resolve(version + ".json");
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
              + reportPath);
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
