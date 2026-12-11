package com.gnovoab.casino;

import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

@DisplayName("Casino Architecture & Harness Fitness Functions")
class ArchitectureRulesTest {

  private static final JavaClasses CLASSES =
      new ClassFileImporter()
          .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
          .importPackages("com.gnovoab.casino");

  @Test
  @DisplayName("Controllers must not access repositories directly")
  void controllersShouldNotAccessRepositories() {
    noClasses()
        .that()
        .resideInAPackage("..controller..")
        .should()
        .dependOnClassesThat()
        .resideInAPackage("..repository..")
        .allowEmptyShould(true)
        .check(CLASSES);
  }

  @Test
  @DisplayName("Wallet package must not depend on player controllers")
  void walletShouldNotDependOnPlayerControllers() {
    noClasses()
        .that()
        .resideInAPackage("..wallet..")
        .should()
        .dependOnClassesThat()
        .resideInAPackage("..player.controller..")
        .allowEmptyShould(true)
        .check(CLASSES);
  }

  @Test
  @DisplayName("Transactional classes must not depend on external compliance adapters")
  void transactionalMethodsMustNotCallComplianceAdapters() {
    noClasses()
        .that()
        .containAnyMethodsThat(annotatedWith(Transactional.class))
        .should()
        .dependOnClassesThat()
        .resideInAPackage("..compliance..")
        .allowEmptyShould(true)
        .check(CLASSES);
  }

  @Test
  @DisplayName("Business packages must use injected Clock instead of LocalDate.now or Instant.now")
  void businessPackagesMustUseInjectedClock() {
    noClasses()
        .that()
        .resideInAnyPackage("..player..", "..wallet..")
        .should()
        .callMethod(LocalDate.class, "now")
        .orShould()
        .callMethod(Instant.class, "now")
        .allowEmptyShould(true)
        .check(CLASSES);
  }
}
