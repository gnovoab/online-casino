package com.gnovoab.virtualsports.football.engine;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.engine.odds.ForbiddenRandomFixture;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Random;
import java.util.SplittableRandom;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

@DisplayName("Engine Architecture & Harness Fitness Functions")
class ArchitectureRulesTest {

  private static final String ENGINE_PACKAGE = "com.gnovoab.virtualsports.football.engine..";

  private static final JavaClasses CLASSES =
      new ClassFileImporter()
          .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
          .importPackages("com.gnovoab.virtualsports.football.engine");

  private static final ArchRule OUTBOX_ONLY_KAFKA_PRODUCER_BOUNDARY =
      noClasses()
          .that()
          .resideInAPackage(ENGINE_PACKAGE)
          .and()
          .resideOutsideOfPackage("..infrastructure.outbox..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("org.apache.kafka.clients.producer..")
          .orShould()
          .dependOnClassesThat()
          .haveFullyQualifiedName("org.springframework.kafka.core.KafkaTemplate")
          .orShould()
          .dependOnClassesThat()
          .haveFullyQualifiedName("org.apache.kafka.clients.producer.KafkaProducer")
          .as("REQ-FB-006: only ..infrastructure.outbox.. may import Kafka producer APIs")
          .because(
              "Engine state changes must commit atomically with outbox_events; only the"
                  + " ordered outbox relay publishes to Kafka");

  private static final ArchRule NO_DIRECT_TIME_IN_ENGINE =
      noClasses()
          .that()
          .resideInAPackage(ENGINE_PACKAGE)
          .should()
          .callMethod(Instant.class, "now")
          .orShould()
          .callMethod(LocalDate.class, "now")
          .orShould()
          .callMethod(LocalDateTime.class, "now")
          .as("REQ-FB-028: Engine code must use the injected java.time.Clock, never *.now()")
          .because("deterministic replay requires all time to come from the injected Clock");

  private static final ArchRule NO_DIRECT_RANDOM_IN_OUTCOME_PACKAGES =
      noClasses()
          .that()
          .resideInAnyPackage("..engine.league..", "..engine.match..", "..engine.odds..")
          .should()
          .callMethod(Math.class, "random")
          .orShould()
          .dependOnClassesThat()
          .areAssignableTo(Random.class)
          .orShould()
          .dependOnClassesThat()
          .areAssignableTo(SplittableRandom.class)
          .as("REQ-FB-028: outcome randomness must flow through RngPort")
          .because("golden replay determinism forbids direct random APIs in outcome packages");

  private static final ArchRule OPERATOR_AGNOSTIC_ENGINE =
      noClasses()
          .that()
          .resideInAPackage(ENGINE_PACKAGE)
          .should()
          .dependOnClassesThat()
          .haveNameMatching("com\\.gnovoab\\.casino\\..*")
          .as("REQ-FB-004: Engine must not depend on casino/player/bet/wallet concepts")
          .because("the Feed Engine is operator- and currency-agnostic");

  private static final ArchRule CONTROLLERS_DO_NOT_ACCESS_REPOSITORIES =
      noClasses()
          .that()
          .resideInAPackage("..engine..controller..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("..repository..")
          .as("layering: controller -> service -> repository")
          .because("controllers must delegate to services, never repositories directly")
          .allowEmptyShould(true);

  private static final ArchRule SNAPSHOT_CONTROLLER_IS_READ_ONLY =
      noClasses()
          .that()
          .resideInAPackage("..engine.snapshot..")
          .and()
          .areAnnotatedWith(org.springframework.web.bind.annotation.RestController.class)
          .should()
          .dependOnClassesThat()
          .resideInAPackage("..outbox..")
          .as("REQ-FB-011: Snapshot API must remain read-only and never depend on the outbox")
          .because("snapshot queries are read-only and never write or publish events")
          .allowEmptyShould(true);

  @Test
  @DisplayName("Rule scopes select real scaffold classes so the suite is non-vacuous")
  void ruleScopesSelectRealClasses() {
    assertThat(CLASSES.that(resideInAPackage("..engine.config.."))).isNotEmpty();
    assertThat(CLASSES.that(resideInAPackage("..engine.simulation.."))).isNotEmpty();
    assertThat(CLASSES.that(assignableTo(Object.class))).isNotEmpty();
  }

  @Test
  @DisplayName(
      "Outbox-only Kafka producer boundary passes production and rejects a violating fixture")
  void outboxOnlyKafkaProducerBoundaryIsEnforced() {
    OUTBOX_ONLY_KAFKA_PRODUCER_BOUNDARY.check(CLASSES);

    JavaClasses fixture =
        new ClassFileImporter().importClasses(ForbiddenKafkaProducerFixture.class);
    assertThatThrownBy(() -> OUTBOX_ONLY_KAFKA_PRODUCER_BOUNDARY.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("REQ-FB-006");
  }

  @Test
  @DisplayName("Deterministic time rule passes production and rejects a violating fixture")
  void deterministicTimeRuleIsEnforced() {
    NO_DIRECT_TIME_IN_ENGINE.check(CLASSES);

    JavaClasses fixture = new ClassFileImporter().importClasses(ForbiddenTimeFixture.class);
    assertThatThrownBy(() -> NO_DIRECT_TIME_IN_ENGINE.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("REQ-FB-028");
  }

  @Test
  @DisplayName("RngPort randomness rule rejects direct random usage in an outcome package")
  void deterministicRandomnessRuleIsEnforced() {
    JavaClasses fixture = new ClassFileImporter().importClasses(ForbiddenRandomFixture.class);
    assertThatThrownBy(() -> NO_DIRECT_RANDOM_IN_OUTCOME_PACKAGES.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("REQ-FB-028");
  }

  @Test
  @DisplayName("Operator-agnostic rule rejects casino package dependency")
  void operatorAgnosticRuleIsEnforced() {
    OPERATOR_AGNOSTIC_ENGINE.check(CLASSES);

    JavaClasses fixture =
        new ClassFileImporter().importClasses(ForbiddenCasinoDependencyFixture.class);
    assertThatThrownBy(() -> OPERATOR_AGNOSTIC_ENGINE.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("REQ-FB-004");
  }

  @Test
  @DisplayName("Layering and read-only snapshot rules cover the engine scaffold")
  void layeringAndSnapshotRulesPass() {
    CONTROLLERS_DO_NOT_ACCESS_REPOSITORIES.check(CLASSES);
    SNAPSHOT_CONTROLLER_IS_READ_ONLY.check(CLASSES);
  }

  @Test
  @DisplayName("Transactional classes must not depend on outbox relay infrastructure")
  void transactionalMethodsCannotCallOutboxRelay() {
    noClasses()
        .that()
        .containAnyMethodsThat(annotatedWith(Transactional.class))
        .should()
        .dependOnClassesThat()
        .resideInAPackage("..infrastructure.outbox..")
        .allowEmptyShould(true)
        .check(CLASSES);
  }

  @Test
  @DisplayName("Empty rule selections fail loudly (failOnEmptyShould is live)")
  void emptySelectionFailsRule() {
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

  static class ForbiddenKafkaProducerFixture {
    Class<?> producerType() {
      return org.springframework.kafka.core.KafkaTemplate.class;
    }
  }

  static class ForbiddenTimeFixture {
    Instant now() {
      return Instant.now();
    }
  }

  static class ForbiddenCasinoDependencyFixture {
    Class<?> casinoType() {
      return com.gnovoab.casino.FakeCasinoBoundary.class;
    }
  }
}
