package com.gnovoab.virtualsports.football.sportsbook;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.sportsbook.feed.ForbiddenFeedHttpFixture;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.client.RestClient;
import org.springframework.web.filter.OncePerRequestFilter;

@DisplayName("Sportsbook Architecture & Harness Fitness Functions")
@SuppressWarnings("NullAway")
class ArchitectureRulesTest {

  private static final String SPORTSBOOK_PACKAGE =
      "com.gnovoab.virtualsports.football.sportsbook..";

  private static final JavaClasses CLASSES =
      new ClassFileImporter()
          .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
          .importPackages("com.gnovoab.virtualsports.football.sportsbook");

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
          .because("transactions are short DB-only critical sections; external calls run outside");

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

  private static final ArchRule FEED_CONSUMER_HAS_NO_OUTBOUND_HTTP =
      noClasses()
          .that()
          .resideInAPackage("..sportsbook.feed..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.springframework.web.client..", "..sportsbook.walletclient.http..")
          .as("REQ-FB-012: Kafka consumer feed path has zero outbound HTTP")
          .because("wallet and snapshot HTTP calls must happen outside poll()/apply transactions");

  private static final ArchRule FILTERS_ARE_NOT_COMPONENTS =
      noClasses()
          .that()
          .areAssignableTo(Filter.class)
          .should()
          .beAnnotatedWith(Component.class)
          .orShould()
          .beAnnotatedWith(org.springframework.stereotype.Service.class)
          .as("filters must be instantiated in SecurityConfig, never component-scanned")
          .because("filter wiring stays explicit and reviewable");

  private static final ArchRule CONTROLLERS_DO_NOT_ACCESS_REPOSITORIES_OR_WORKERS =
      noClasses()
          .that()
          .resideInAPackage("..sportsbook.web..")
          .should()
          .dependOnClassesThat(JavaClass.Predicates.simpleNameEndingWith("Repository"))
          .orShould()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "..sportsbook.settlement.worker..",
              "..sportsbook.bet.reconciliation..",
              "..sportsbook.quarantine.replay..",
              "..sportsbook.quarantine.dlq..",
              "..sportsbook.feed.consumer..")
          .as("layering: controller -> service only")
          .because("controllers must not bypass guarded state transitions or repositories");

  private static final ArchRule ONLY_DLQ_PACKAGE_USES_KAFKA_PRODUCER =
      noClasses()
          .that()
          .resideInAPackage(SPORTSBOOK_PACKAGE)
          .and()
          .resideOutsideOfPackage("..sportsbook.quarantine.dlq..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("org.apache.kafka.clients.producer..")
          .orShould()
          .dependOnClassesThat()
          .haveFullyQualifiedName("org.springframework.kafka.core.KafkaTemplate")
          .as("only quarantine.dlq DlqAlertRelay may import Kafka producer APIs")
          .because("DLQ publishing is the only Sportsbook Kafka producer path");

  private static final ArchRule WALLETCLIENT_HTTP_ONLY_IN_WALLETCLIENT_OR_CONFIG =
      noClasses()
          .that()
          .resideInAPackage(SPORTSBOOK_PACKAGE)
          .and()
          .resideOutsideOfPackage("..sportsbook.walletclient..")
          .and()
          .resideOutsideOfPackage("..sportsbook.config..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("..sportsbook.walletclient.http..")
          .as(
              "only walletclient (and its config wiring) may build casino URLs or read signing keys")
          .because("casino URL construction and Service JWT key custody stay in walletclient");

  private static final ArchRule WALLETCLIENT_HAS_NO_PLAYER_JWT_HANDLING =
      noClasses()
          .that()
          .resideInAPackage("..sportsbook.walletclient..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("..sportsbook.auth..")
          .as("walletclient must never handle player JWTs")
          .because("player JWTs are never forwarded to /v1/internal/wallets/**");

  private static final ArchRule DOMAIN_PACKAGES_HAVE_NO_DIRECT_OUTBOUND_HTTP =
      noClasses()
          .that()
          .resideInAnyPackage(
              "..sportsbook.feed..",
              "..sportsbook.bet..",
              "..sportsbook.settlement..",
              "..sportsbook.quarantine..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("org.springframework.web.client..")
          .as("domain transaction/worker packages have no direct outbound HTTP")
          .because("only walletclient.http, auth.jwks and snapshot recovery adapters use HTTP");

  @Test
  @DisplayName("Rule scopes select real classes so the suite is non-vacuous")
  void ruleScopesSelectRealClasses() {
    assertThat(CLASSES.that(resideInAPackage("..sportsbook.config.."))).isNotEmpty();
    assertThat(CLASSES.that(resideInAPackage("..sportsbook.feed.."))).isNotEmpty();
    assertThat(CLASSES.that(resideInAPackage("..sportsbook.web.."))).isNotEmpty();
    assertThat(CLASSES.that(resideInAPackage("..sportsbook.quarantine.dlq.."))).isNotEmpty();
    assertThat(CLASSES.that(resideInAPackage("..sportsbook.walletclient.."))).isNotEmpty();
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
  @DisplayName("Controller layering, DLQ producer isolation and wallet boundaries hold")
  void packageBoundariesHold() {
    CONTROLLERS_DO_NOT_ACCESS_REPOSITORIES_OR_WORKERS.check(CLASSES);
    ONLY_DLQ_PACKAGE_USES_KAFKA_PRODUCER.check(CLASSES);
    WALLETCLIENT_HTTP_ONLY_IN_WALLETCLIENT_OR_CONFIG.check(CLASSES);
    WALLETCLIENT_HAS_NO_PLAYER_JWT_HANDLING.check(CLASSES);
    DOMAIN_PACKAGES_HAVE_NO_DIRECT_OUTBOUND_HTTP.check(CLASSES);
  }

  @Test
  @DisplayName("DLQ producer rule rejects a KafkaTemplate dependency outside quarantine.dlq")
  void dlqProducerRuleRejectsFixture() {
    JavaClasses fixture =
        new ClassFileImporter().importClasses(ForbiddenKafkaProducerFixture.class);
    assertThatThrownBy(() -> ONLY_DLQ_PACKAGE_USES_KAFKA_PRODUCER.check(fixture))
        .isInstanceOf(AssertionError.class);
  }

  @Test
  @DisplayName("No backoffice/replay/control endpoints and only POST /v1/bets placement")
  void playerApiHasNoBackofficeOrReplayEndpoints() {
    List<String> mutationMethods = new ArrayList<>();
    Pattern backofficeName = Pattern.compile(".*(Replay|Backoffice|Admin|Quarantine|KillSwitch).*");
    for (JavaClass javaClass : CLASSES.that(resideInAPackage("..sportsbook.web.."))) {
      assertThat(javaClass.getSimpleName()).doesNotMatch(backofficeName);
      for (JavaMethod method : javaClass.getMethods()) {
        if (method.isAnnotatedWith(PostMapping.class)
            || method.isAnnotatedWith(PutMapping.class)
            || method.isAnnotatedWith(PatchMapping.class)
            || method.isAnnotatedWith(DeleteMapping.class)) {
          mutationMethods.add(javaClass.getSimpleName() + "#" + method.getName());
        }
      }
    }
    assertThat(mutationMethods).containsExactly("BetsController#placeBet");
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

  static class ForbiddenKafkaProducerFixture {
    String describe(org.springframework.kafka.core.KafkaTemplate<String, String> template) {
      return template.toString();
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
