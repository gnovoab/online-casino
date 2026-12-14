package com.gnovoab.casino;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
  @DisplayName("Rule scopes must select real classes so no rule can pass vacuously")
  void ruleScopesMustSelectRealClasses() {
    for (String pkg :
        new String[] {
          "..player..",
          "..wallet..",
          "..compliance..",
          "..controller..",
          "..player.controller..",
          "..repository.."
        }) {
      assertThat(CLASSES.that(resideInAPackage(pkg))).as("classes in %s", pkg).isNotEmpty();
    }
  }

  @Test
  @DisplayName("failOnEmptyShould is live: a rule on an empty selection must fail")
  void emptySelectionMustFailTheRule() {
    assertThatThrownBy(() ->
            noClasses()
                .that()
                .resideInAPackage("..nonexistent..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("..repository..")
                .check(CLASSES))
        .isInstanceOf(AssertionError.class);
  }

  @Test
  @DisplayName("Controllers must not access repositories directly")
  void controllersShouldNotAccessRepositories() {
    noClasses()
        .that()
        .resideInAPackage("..controller..")
        .should()
        .dependOnClassesThat()
        .resideInAPackage("..repository..")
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
        .check(CLASSES);
  }
}
