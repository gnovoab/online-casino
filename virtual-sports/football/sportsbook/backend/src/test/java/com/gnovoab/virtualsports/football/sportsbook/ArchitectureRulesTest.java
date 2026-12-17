package com.gnovoab.virtualsports.football.sportsbook;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.sportsbook.feed.ForbiddenFeedHttpFixture;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.Random;
import java.util.SplittableRandom;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import org.springframework.web.filter.OncePerRequestFilter;

@DisplayName("Sportsbook Architecture & Harness Fitness Functions")
class ArchitectureRulesTest {

  private static final String SPORTSBOOK_PACKAGE =
      "com.gnovoab.virtualsports.football.sportsbook..";

  private static final JavaClasses CLASSES =
      new ClassFileImporter()
          .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
          .importPackages("com.gnovoab.virtualsports.football.sportsbook");

  // #129: no @Transactional production classes exist until the feature slices land; violation
  // fixtures below prove the rule catches both class-level and method-level annotations.
  private static final ArchRule NO_HTTP_OR_KAFKA_IN_TRANSACTIONAL_METHODS =
      noClasses()
          .that()
          .areAnnotatedWith(Transactional.class)
          .or()
          .containAnyMethodsThat(annotatedWith(Transactional.class))
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.springframework.web.client..",
              "..sportsbook.walletclient.http..",
              "org.apache.kafka.clients.producer..")
          .orShould()
          .dependOnClassesThat()
          .haveFullyQualifiedName("org.springframework.kafka.core.KafkaTemplate")
          .as("zero outbound HTTP/Kafka inside @Transactional classes or methods")
          .because("transactions are short DB-only critical sections; external calls run outside")
          .allowEmptyShould(true);

  private static final ArchRule NO_DIRECT_TIME_IN_SPORTSBOOK =
      noClasses()
          .that()
          .resideInAPackage(SPORTSBOOK_PACKAGE)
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
          .as("REQ-FB-028: Sportsbook must use the injected java.time.Clock, never *.now()")
          .because("TTL, lease, and backoff checks must use the injected Clock");

  private static final ArchRule NO_DIRECT_RANDOM_IN_SPORTSBOOK =
      noClasses()
          .that()
          .resideInAPackage(SPORTSBOOK_PACKAGE)
          .should()
          .callMethod(Math.class, "random")
          .orShould()
          .dependOnClassesThat()
          .areAssignableTo(Random.class)
          .orShould()
          .dependOnClassesThat()
          .areAssignableTo(SplittableRandom.class)
          .as("Sportsbook performs no outcome randomness")
          .because("odds/results come from trusted feed events, never local RNG");

  // #129: no feed package exists in the scaffold yet; drop allowEmptyShould once it lands.
  private static final ArchRule FEED_CONSUMER_HAS_NO_OUTBOUND_HTTP =
      noClasses()
          .that()
          .resideInAPackage("..sportsbook.feed..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.springframework.web.client..", "..sportsbook.walletclient.http..")
          .as("REQ-FB-012: Kafkaconsumer feed path has zero outbound HTTP")
          .because("wallet and snapshot HTTP calls must happen outside poll()/apply transactions")
          .allowEmptyShould(true);

  // #129: filters are added in the feature slices; keep the rule wired with fixture proof.
  private static final ArchRule FILTERS_ARE_NOT_COMPONENTS =
      noClasses()
          .that()
          .areAssignableTo(Filter.class)
          .should()
          .beAnnotatedWith(Component.class)
          .orShould()
          .beAnnotatedWith(org.springframework.stereotype.Service.class)
          .as("filters must be instantiated in SecurityConfig, never component-scanned")
          .because("filter wiring stays explicit and reviewable")
          .allowEmptyShould(true);

  // #129: no controllers exist in the scaffold yet; drop allowEmptyShould once they land.
  private static final ArchRule CONTROLLERS_DO_NOT_ACCESS_REPOSITORIES_OR_WORKERS =
      noClasses()
          .that()
          .resideInAPackage("..sportsbook..controller..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("..repository..", "..settlement.worker..", "..reconciliation..")
          .as("layering: controller -> service only")
          .because("controllers must not bypass guarded state transitions or repositories")
          .allowEmptyShould(true);

  @Test
  @DisplayName("Rule scopes select real scaffold classes so the suite is non-vacuous")
  void ruleScopesSelectRealClasses() {
    assertThat(CLASSES.that(resideInAPackage("..sportsbook.config.."))).isNotEmpty();
    assertThat(CLASSES.that(resideInAPackage(SPORTSBOOK_PACKAGE))).isNotEmpty();
  }

  @Test
  @DisplayName("Transactional boundary rule rejects method- and class-level HTTP/Kafka fixtures")
  void transactionalBoundaryRuleIsEnforced() {
    NO_HTTP_OR_KAFKA_IN_TRANSACTIONAL_METHODS.check(CLASSES);

    JavaClasses methodLevelFixture =
        new ClassFileImporter().importClasses(ForbiddenTransactionalHttpFixture.class);
    assertThatThrownBy(() -> NO_HTTP_OR_KAFKA_IN_TRANSACTIONAL_METHODS.check(methodLevelFixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("outbound HTTP");

    JavaClasses classLevelFixture =
        new ClassFileImporter().importClasses(ForbiddenClassLevelTransactionalHttpFixture.class);
    assertThatThrownBy(() -> NO_HTTP_OR_KAFKA_IN_TRANSACTIONAL_METHODS.check(classLevelFixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("outbound HTTP");
  }

  @Test
  @DisplayName("Deterministic time rule rejects fixtures calling Instant/Offset/Zoned now")
  void deterministicTimeRuleIsEnforced() {
    NO_DIRECT_TIME_IN_SPORTSBOOK.check(CLASSES);

    JavaClasses instantFixture = new ClassFileImporter().importClasses(ForbiddenTimeFixture.class);
    assertThatThrownBy(() -> NO_DIRECT_TIME_IN_SPORTSBOOK.check(instantFixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("REQ-FB-028");

    JavaClasses offsetFixture =
        new ClassFileImporter().importClasses(ForbiddenOffsetTimeFixture.class);
    assertThatThrownBy(() -> NO_DIRECT_TIME_IN_SPORTSBOOK.check(offsetFixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("REQ-FB-028");

    JavaClasses zonedFixture =
        new ClassFileImporter().importClasses(ForbiddenZonedTimeFixture.class);
    assertThatThrownBy(() -> NO_DIRECT_TIME_IN_SPORTSBOOK.check(zonedFixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("REQ-FB-028");
  }

  @Test
  @DisplayName("No-direct-randomness rule rejects a fixture constructing Random")
  void deterministicRandomnessRuleIsEnforced() {
    NO_DIRECT_RANDOM_IN_SPORTSBOOK.check(CLASSES);

    JavaClasses fixture = new ClassFileImporter().importClasses(ForbiddenRandomFixture.class);
    assertThatThrownBy(() -> NO_DIRECT_RANDOM_IN_SPORTSBOOK.check(fixture))
        .isInstanceOf(AssertionError.class);
  }

  @Test
  @DisplayName("Feed package cannot depend on outbound HTTP or wallet HTTP adapter")
  void feedConsumerHttpBoundaryIsEnforced() {
    FEED_CONSUMER_HAS_NO_OUTBOUND_HTTP.check(CLASSES);

    JavaClasses fixture = new ClassFileImporter().importClasses(ForbiddenFeedHttpFixture.class);
    assertThatThrownBy(() -> FEED_CONSUMER_HAS_NO_OUTBOUND_HTTP.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("REQ-FB-012");
  }

  @Test
  @DisplayName("Component-annotated filter fixture is rejected")
  void filterConstructionHygieneIsEnforced() {
    FILTERS_ARE_NOT_COMPONENTS.check(CLASSES);

    JavaClasses fixture =
        new ClassFileImporter().importClasses(ForbiddenComponentFilterFixture.class);
    assertThatThrownBy(() -> FILTERS_ARE_NOT_COMPONENTS.check(fixture))
        .isInstanceOf(AssertionError.class);
  }

  @Test
  @DisplayName("Controller layering rule covers the sportsbook scaffold")
  void controllerLayeringRulePasses() {
    CONTROLLERS_DO_NOT_ACCESS_REPOSITORIES_OR_WORKERS.check(CLASSES);
  }

  static class ForbiddenTransactionalHttpFixture {
    @Transactional
    RestClient.Builder client() {
      return RestClient.builder();
    }
  }

  @Transactional
  static class ForbiddenClassLevelTransactionalHttpFixture {
    RestClient.Builder client() {
      return RestClient.builder();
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

  static class ForbiddenRandomFixture {
    int draw() {
      return new Random().nextInt(10);
    }
  }

  @Component
  static class ForbiddenComponentFilterFixture extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(
        HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
        throws ServletException, IOException {
      filterChain.doFilter(request, response);
    }
  }
}
