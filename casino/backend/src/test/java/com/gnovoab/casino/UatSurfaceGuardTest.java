package com.gnovoab.casino;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Guards the hosted UAT artifact (board #241, R-SEED-1 / R-SURF-4): seed, reset, admin and debug
 * code must live out-of-band and never ship in the bootJar. The bootJar packages exactly the main
 * class and resource output scanned here.
 */
@DisplayName("UAT artifact surface guard: no seed/reset/admin/debug code in the bootJar")
class UatSurfaceGuardTest {

  private static final Pattern FORBIDDEN =
      Pattern.compile(".*(seed|reset|admin|debug).*", Pattern.CASE_INSENSITIVE);

  @Test
  @DisplayName("no main class has a seed/reset/admin/debug name")
  void noForbiddenClasses() {
    List<String> names =
        new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.gnovoab.casino")
                .stream()
                .map(JavaClass::getName)
                .toList();
    assertThat(names)
        .as("main classes were scanned")
        .contains("com.gnovoab.casino.CasinoApplication");
    assertThat(names.stream().filter(name -> FORBIDDEN.matcher(name).matches())).isEmpty();
  }

  @Test
  @DisplayName("no main resource (migration, script, data) has a seed/reset/admin/debug name")
  void noForbiddenResources() throws IOException {
    Path resources = Path.of("src/main/resources");
    assertThat(resources).isDirectory();
    try (Stream<Path> files = Files.walk(resources)) {
      List<String> offenders =
          files
              .filter(Files::isRegularFile)
              .map(path -> resources.relativize(path).toString())
              .filter(name -> FORBIDDEN.matcher(name).matches())
              .toList();
      assertThat(offenders).isEmpty();
    }
  }
}
