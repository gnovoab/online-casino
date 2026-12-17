package com.gnovoab.virtualsports.football.engine;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackage;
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
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.Random;
import java.util.SplittableRandom;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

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
          .orShould()
          .callMethod(OffsetDateTime.class, "now")
          .orShould()
          .callMethod(ZonedDateTime.class, "now")
          .as("REQ-FB-028: Engine code must use the injected java.time.Clock, never *.now()")
          .because("deterministic replay requires all time to come from the injected Clock");

  // Scope covers every production engine package except ..engine.simulation.., where the
  // deterministic SeededRng adapter and its RngPort interface live. The rule is non-vacuous today
  // (engine.config / application classes are selected) and catches future outcome-package slips.
  private static final ArchRule NO_DIRECT_RANDOM_IN_ENGINE =
      noClasses()
          .that()
          .resideInAPackage(ENGINE_PACKAGE)
          .and()
          .resideOutsideOfPackage("..engine.simulation..")
          .should()
          .callMethod(Math.class, "random")
          .orShould()
          .dependOnClassesThat()
          .areAssignableTo(Random.class)
          .orShould()
          .dependOnClassesThat()
          .areAssignableTo(SplittableRandom.class)
          .as("REQ-FB-028: outcome randomness must flow through RngPort")
          .because(
              "golden replay determinism forbids direct random APIs outside the deterministic"
                  + " simulation adapter package");

  private static final ArchRule OPERATOR_AGNOSTIC_ENGINE =
      noClasses()
          .that()
          .resideInAPackage(ENGINE_PACKAGE)
          .should()
          .dependOnClassesThat()
          .haveNameMatching("com\\.gnovoab\\.casino\\..*")
          .as("REQ-FB-004: Engine must not depend on casino/player/bet/wallet concepts")
          .because("the Feed Engine is operator- and currency-agnostic");

  // #129: no controllers exist in the scaffold yet; drop allowEmptyShould once they land.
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

  // #129: no snapshot package exists in the scaffold yet; drop allowEmptyShould once it lands.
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

  // #129: no @Transactional production classes exist until the feature slices land; violation
  // fixtures below prove the rule catches both class-level and method-level annotations.
  private static final ArchRule NO_NETWORK_OR_KAFKA_IN_TRANSACTIONAL_METHODS =
      noClasses()
          .that()
          .areAnnotatedWith(Transactional.class)
          .or()
          .containAnyMethodsThat(annotatedWith(Transactional.class))
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.springframework.web.client..",
              "org.apache.kafka.clients.producer..",
              "..infrastructure.outbox..")
          .orShould()
          .dependOnClassesThat()
          .haveFullyQualifiedName("org.springframework.kafka.core.KafkaTemplate")
          .as("zero outbound HTTP/Kafka inside @Transactional classes or methods")
          .because("transactions are short DB-only critical sections; external calls run outside")
          .allowEmptyShould(true);

  @Test
  @DisplayName("Rule scopes select real scaffold classes so the suite is non-vacuous")
  void ruleScopesSelectRealClasses() {
    assertThat(CLASSES.that(resideInAPackage("..engine.config.."))).isNotEmpty();
    assertThat(CLASSES.that(resideInAPackage("..engine.simulation.."))).isNotEmpty();
    assertThat(CLASSES.that(assignableTo(Object.class))).isNotEmpty();
    assertThat(
            CLASSES.that(
                resideInAPackage(ENGINE_PACKAGE)
                    .and(resideOutsideOfPackage("..engine.simulation.."))))
        .isNotEmpty();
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
  @DisplayName("Deterministic time rule passes production and rejects violating fixtures")
  void deterministicTimeRuleIsEnforced() {
    NO_DIRECT_TIME_IN_ENGINE.check(CLASSES);

    JavaClasses instantFixture = new ClassFileImporter().importClasses(ForbiddenTimeFixture.class);
    assertThatThrownBy(() -> NO_DIRECT_TIME_IN_ENGINE.check(instantFixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("REQ-FB-028");

    JavaClasses offsetFixture =
        new ClassFileImporter().importClasses(ForbiddenOffsetTimeFixture.class);
    assertThatThrownBy(() -> NO_DIRECT_TIME_IN_ENGINE.check(offsetFixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("REQ-FB-028");

    JavaClasses zonedFixture =
        new ClassFileImporter().importClasses(ForbiddenZonedTimeFixture.class);
    assertThatThrownBy(() -> NO_DIRECT_TIME_IN_ENGINE.check(zonedFixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("REQ-FB-028");
  }

  @Test
  @DisplayName("RngPort randomness rule passes production and rejects direct random usage")
  void deterministicRandomnessRuleIsEnforced() {
    NO_DIRECT_RANDOM_IN_ENGINE.check(CLASSES);

    JavaClasses fixture = new ClassFileImporter().importClasses(ForbiddenRandomFixture.class);
    assertThatThrownBy(() -> NO_DIRECT_RANDOM_IN_ENGINE.check(fixture))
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
  @DisplayName(
      "Transactional classes and methods must not depend on HTTP, Kafka producers, or outbox relay")
  void transactionalNetworkAndKafkaBoundaryIsEnforced() {
    NO_NETWORK_OR_KAFKA_IN_TRANSACTIONAL_METHODS.check(CLASSES);

    JavaClasses classLevelFixture =
        new ClassFileImporter().importClasses(ForbiddenClassLevelTransactionalHttpFixture.class);
    assertThatThrownBy(() -> NO_NETWORK_OR_KAFKA_IN_TRANSACTIONAL_METHODS.check(classLevelFixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("outbound HTTP");

    JavaClasses methodLevelFixture =
        new ClassFileImporter().importClasses(ForbiddenTransactionalKafkaFixture.class);
    assertThatThrownBy(() -> NO_NETWORK_OR_KAFKA_IN_TRANSACTIONAL_METHODS.check(methodLevelFixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("outbound HTTP");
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

  static class ForbiddenOffsetTimeFixture {
    @SuppressWarnings("JavaTimeDefaultTimeZone")
    OffsetDateTime now() {
      return OffsetDateTime.now();
    }
  }

  static class ForbiddenZonedTimeFixture {
    @SuppressWarnings("JavaTimeDefaultTimeZone")
    ZonedDateTime now() {
      return ZonedDateTime.now();
    }
  }

  static class ForbiddenCasinoDependencyFixture {
    Class<?> casinoType() {
      return com.gnovoab.casino.FakeCasinoBoundary.class;
    }
  }

  @Transactional
  static class ForbiddenClassLevelTransactionalHttpFixture {
    RestClient.Builder client() {
      return RestClient.builder();
    }
  }

  static class ForbiddenTransactionalKafkaFixture {
    @Transactional
    Class<?> producerType() {
      return org.apache.kafka.clients.producer.KafkaProducer.class;
    }
  }
}
