package com.gnovoab.virtualsports.football.gate;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Mechanical JaCoCo/Pitest scope gate: derives each module's production packages (root package plus
 * all subpackages with production Java types) from production sources, and rejects ungated,
 * unmatched, zero-line or missing packages. Lives in buildSrc for configuration-cache safety.
 */
public final class JacocoScopeGate {
  private JacocoScopeGate() {}

  public static List<String> deriveProductionPackages(File sourceDir, String basePackage) {
    if (!sourceDir.isDirectory()) {
      throw new IllegalArgumentException("Missing production source directory: " + sourceDir);
    }
    try (Stream<Path> paths = Files.walk(sourceDir.toPath())) {
      List<File> files = paths.filter(Files::isRegularFile)
          .filter(JacocoScopeGate::isProductionSource).map(Path::toFile).sorted().toList();
      return deriveProductionPackages(files, sourceDir, basePackage);
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to scan production sources under " + sourceDir, e);
    }
  }

  public static List<String> deriveProductionPackages(
      Collection<File> sourceFiles, File sourceDir, String basePackage) {
    Path root = sourceDir.toPath();
    TreeSet<String> packages = new TreeSet<>();
    for (File sourceFile : sourceFiles) {
      Path relative = root.relativize(sourceFile.toPath());
      if (!isProductionSource(relative)) continue;
      Path dir = relative.getParent();
      String pkg = dir == null ? "" : dir.toString().replace(File.separatorChar, '.');
      if (!pkg.equals(basePackage) && !pkg.startsWith(basePackage + ".")) {
        throw new IllegalStateException("Production source " + relative + " resolves to package '"
            + pkg + "' outside module base package " + basePackage);
      }
      packages.add(pkg);
    }
    if (packages.isEmpty()) {
      throw new IllegalStateException(
          "No production Java packages found under " + sourceDir + " for " + basePackage);
    }
    return List.copyOf(packages);
  }

  // package-info/module-info carry metadata only (no executable lines); JaCoCo/Pitest never
  // measure them, so they do not create gateable code packages.
  private static boolean isProductionSource(Path path) {
    String name = path.getFileName().toString();
    return name.endsWith(".java") && !name.equals("package-info.java")
        && !name.equals("module-info.java");
  }

  public static boolean includeMatches(String pattern, String packageName) {
    StringBuilder regex = new StringBuilder("^");
    for (char ch : pattern.toCharArray()) {
      if (ch == '*') regex.append(".*");
      else if (ch == '?') regex.append('.');
      else regex.append(Pattern.quote(String.valueOf(ch)));
    }
    return packageName.matches(regex.append('$').toString());
  }

  private static boolean matchesAny(Collection<String> patterns, String pkg) {
    return patterns.stream().anyMatch(pattern -> includeMatches(pattern, pkg));
  }
  public static List<String> violations(File report, Collection<String> productionPackages,
      Collection<String> gatedIncludes, String basePackage) {
    Map<String, Integer> linesByPackage = readReportPackageLines(report);
    TreeSet<String> production = new TreeSet<>(productionPackages);
    List<String> includes = List.copyOf(gatedIncludes);
    List<String> violations = new ArrayList<>();
    if (production.isEmpty()) violations.add("no production packages were derived for " + basePackage);
    List<String> ungatedProduction =
        production.stream().filter(pkg -> !matchesAny(includes, pkg)).toList();
    if (!ungatedProduction.isEmpty()) {
      violations.add("production packages outside gated includes: " + ungatedProduction);
    }
    List<String> reportModulePackages = linesByPackage.keySet().stream()
        .filter(name -> name.equals(basePackage) || name.startsWith(basePackage + ".")).toList();
    List<String> ungatedReport =
        reportModulePackages.stream().filter(pkg -> !matchesAny(includes, pkg)).toList();
    if (!ungatedReport.isEmpty()) {
      violations.add("JaCoCo report contains production packages outside gated includes: "
          + ungatedReport);
    }
    List<String> zeroLineOrMissing =
        production.stream().filter(pkg -> linesByPackage.getOrDefault(pkg, 0) <= 0).toList();
    if (!zeroLineOrMissing.isEmpty()) {
      violations.add(
          "production packages with zero measured lines or missing from JaCoCo report: "
              + zeroLineOrMissing);
    }
    List<String> zeroLineGated = reportModulePackages.stream()
        .filter(pkg -> matchesAny(includes, pkg) && linesByPackage.getOrDefault(pkg, 0) <= 0)
        .toList();
    if (!zeroLineGated.isEmpty()) {
      violations.add("JaCoCo report measures no lines for gated packages: " + zeroLineGated
          + "; coverage would be vacuous");
    }
    List<String> vacuousIncludes = includes.stream().filter(pattern -> linesByPackage.entrySet()
        .stream().filter(entry -> includeMatches(pattern, entry.getKey()))
        .mapToInt(Map.Entry::getValue).sum() <= 0).toList();
    if (!vacuousIncludes.isEmpty()) {
      violations.add("JaCoCo report measures no lines for includes " + vacuousIncludes
          + "; the coverage gate would be vacuous");
    }
    return violations;
  }

  public static void enforce(File report, Collection<String> productionPackages,
      Collection<String> gatedIncludes, String basePackage) {
    List<String> violations = violations(report, productionPackages, gatedIncludes, basePackage);
    if (violations.isEmpty()) return;
    StringBuilder message = new StringBuilder("JaCoCo scope gate failed for " + basePackage + ":");
    for (String violation : violations) message.append("\n - ").append(violation);
    throw new IllegalStateException(message.toString());
  }

  public static String negativeGateSelfTest(File fixtureDir, String basePackage) {
    String root = basePackage;
    String alpha = basePackage + ".alpha";
    String beta = basePackage + ".beta";
    String orphan = basePackage + ".orphan";
    String empty = basePackage + ".empty";
    String ghost = basePackage + ".ghost";
    String extra = basePackage + ".extra";
    List<String> production = List.of(root, alpha, beta);
    Map<String, Integer> goodReport = new LinkedHashMap<>();
    goodReport.put(root, 10);
    goodReport.put(alpha, 5);
    goodReport.put(beta, 4);

    enforce(writeFixture(fixtureDir, "valid", goodReport), production, production, basePackage);
    expectScopeFailure(fixtureDir, basePackage, "ungated-package", reportWith(goodReport, extra, 3),
        List.of(root, alpha, beta, orphan), production, "production packages outside gated includes",
        "JaCoCo report contains production packages outside gated includes");
    expectScopeFailure(fixtureDir, basePackage, "zero-line-package",
        reportWith(goodReport, empty, 0), List.of(root, alpha, beta, empty),
        List.of(root, alpha, beta, empty), "zero measured lines");
    expectScopeFailure(fixtureDir, basePackage, "vacuous-include", goodReport, production,
        List.of(root, alpha, beta, ghost), "measures no lines for includes");
    // Live scope derivation is exercised by deriveProductionPackages on the real modules; a
    // metadata-only package-info.java (e.g. sportsbook settlement.pacing) creates no code package.
    return "verifyJacocoScopeGateTest PASS for " + basePackage
        + ": ungated, zero-line and vacuous scope cases fail the gate";
  }
  private static void expectScopeFailure(File fixtureDir, String basePackage, String scenario,
      Map<String, Integer> reportPackages, List<String> production, List<String> includes,
      String... expectedMessages) {
    File report = writeFixture(fixtureDir, scenario, reportPackages);
    IllegalStateException failure = null;
    try {
      enforce(report, production, includes, basePackage);
    } catch (IllegalStateException expected) {
      failure = expected;
    }
    if (failure == null) {
      throw new IllegalStateException(
          "negative gate test '" + scenario + "' expected the scope gate to fail, but it passed");
    }
    for (String expectedMessage : expectedMessages) {
      if (!failure.getMessage().contains(expectedMessage)) {
        throw new IllegalStateException("negative gate test '" + scenario + "' expected failure"
            + " message containing '" + expectedMessage + "' but got '"
            + failure.getMessage() + "'");
      }
    }
  }

  private static Map<String, Integer> readReportPackageLines(File report) {
    try {
      DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
      NodeList packages =
          factory.newDocumentBuilder().parse(report).getElementsByTagName("package");
      TreeMap<String, Integer> linesByPackage = new TreeMap<>();
      for (int i = 0; i < packages.getLength(); i++) {
        Element pkg = (Element) packages.item(i);
        String name = pkg.getAttribute("name").replace('/', '.');
        int packageLines = 0; // A package without a LINE counter measures zero lines.
        NodeList children = pkg.getChildNodes();
        for (int j = 0; j < children.getLength(); j++) {
          if (children.item(j) instanceof Element element
              && "counter".equals(element.getTagName())
              && "LINE".equals(element.getAttribute("type"))) {
            packageLines = Integer.parseInt(element.getAttribute("missed"))
                + Integer.parseInt(element.getAttribute("covered"));
          }
        }
        linesByPackage.merge(name, packageLines, Integer::sum);
      }
      return linesByPackage;
    } catch (Exception e) {
      throw new IllegalStateException("Cannot read JaCoCo XML report " + report, e);
    }
  }

  private static File writeFixture(File fixtureDir, String name, Map<String, Integer> packageLines) {
    File file = new File(fixtureDir, name + ".xml");
    StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
        + "<report name=\"jacoco-scope-gate-fixture\">\n");
    for (Map.Entry<String, Integer> entry : packageLines.entrySet()) {
      xml.append("  <package name=\"").append(entry.getKey().replace('.', '/')).append("\">");
      if (entry.getValue() != null) {
        xml.append("<counter type=\"LINE\" missed=\"0\" covered=\"")
            .append(entry.getValue()).append("\"/>");
      }
      xml.append("</package>\n");
    }
    xml.append("</report>\n");
    try {
      Files.writeString(file.toPath(), xml.toString(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot write JaCoCo gate fixture " + file, e);
    }
    return file;
  }
  private static Map<String, Integer> reportWith(
      Map<String, Integer> report, String pkg, Integer lines) {
    Map<String, Integer> copy = new LinkedHashMap<>(report);
    copy.put(pkg, lines);
    return copy;
  }
}
