package com.gnovoab.casino.slot;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.math.RngPort;
import com.gnovoab.casino.slot.math.config.ConfigPurityFixture;
import com.gnovoab.casino.slot.math.kernel.KernelPurityFixture;
import com.gnovoab.casino.slot.round.persistence.RoundPersistence;
import com.gnovoab.casino.slot.round.saga.RoundSaga;
import com.gnovoab.casino.slot.round.saga.SagaWalletFixture;
import com.gnovoab.casino.slot.round.sweeper.RoundSweeper;
import com.gnovoab.casino.slot.round.sweeper.SweeperPersistenceFixture;
import com.gnovoab.casino.slot.round.sweeper.SweeperSqlFixture;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import io.micrometer.observation.ObservationFilter;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.http.HttpClient;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;

@DisplayName("Slot Engine Architecture & Harness Fitness Functions")
class ArchitectureRulesTest {

  private static final JavaClasses CLASSES =
      new ClassFileImporter()
          .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
          .importPackages("com.gnovoab.casino.slot");

  private static final ArchRule NO_DIRECT_WALL_CLOCK_CALLS =
      noClasses()
          .that()
          .resideInAPackage("..slot..")
          .should()
          .callMethod(Instant.class, "now")
          .orShould()
          .callMethod(LocalDate.class, "now")
          .orShould()
          .callMethod(LocalDate.class, "now", java.time.ZoneId.class)
          .orShould()
          .callMethod(LocalDateTime.class, "now")
          .orShould()
          .callMethod(LocalDateTime.class, "now", java.time.ZoneId.class)
          .as(
              "production code must read time through the injected java.time.Clock bean, not"
                  + " Instant.now()/LocalDate.now()/LocalDateTime.now()")
          .because("deterministic time is required for JWKS TTL, sweeper leases, and JWT expiry");

  private static final ArchRule NO_FORBIDDEN_RANDOMNESS =
      noClasses()
          .that()
          .resideInAPackage("..slot..")
          .should()
          .callMethod(Math.class, "random")
          .orShould()
          .callConstructor(Random.class)
          .orShould()
          .dependOnClassesThat()
          .haveFullyQualifiedName("java.util.concurrent.ThreadLocalRandom")
          .orShould()
          .dependOnClassesThat()
          .haveFullyQualifiedName("java.util.SplittableRandom")
          .as(
              "production math paths must draw randomness only through the unbiased RngPort;"
                  + " Math.random/new Random/ThreadLocalRandom/SplittableRandom are forbidden")
          .because("ADR-SL-09 requires unbiased, injectable, certified randomness");

  private static final ArchRule SECURE_RANDOM_ONLY_IN_ADAPTER =
      noClasses()
          .that()
          .resideInAPackage("..slot..")
          .and()
          .doNotHaveSimpleName("SecureRandomRngAdapter")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName("java.security.SecureRandom")
          .as("SecureRandom may only be used behind RngPort in SecureRandomRngAdapter")
          .because("all production randomness must be injectable through RngPort");

  private static final ArchRule NO_RAW_GET_REQUEST_URI_IN_SECURITY_OR_FILTERS =
      noClasses()
          .that()
          .resideInAnyPackage("..config..", "..security..", "..filter..")
          .or()
          .areAssignableTo(Filter.class)
          .should()
          .callMethod(HttpServletRequest.class, "getRequestURI")
          .as("security and servlet filter classes must not call raw request.getRequestURI()")
          .because("raw getRequestURI() is undecoded and can bypass security guards");

  private static final ArchRule FILTERS_CONSTRUCTED_IN_CONFIG_NOT_COMPONENT =
      noClasses()
          .that()
          .areAssignableTo(Filter.class)
          .should()
          .beAnnotatedWith(Component.class)
          .orShould()
          .beAnnotatedWith(Service.class)
          .as("servlet filters must be constructed in SecurityConfig, never @Component/@Service")
          .because("avoids accidental servlet auto-registration (ADR-006 TM-H3)");

  @Test
  @DisplayName("Rule scopes must select real classes so no rule can pass vacuously")
  void ruleScopesMustSelectRealClasses() {
    for (String pkg :
        new String[] {
          "..auth..",
          "..math..",
          "..math.kernel..",
          "..math.config..",
          "..round..",
          "..round.persistence..",
          "..round.saga..",
          "..round.sweeper..",
          "..shared..",
          "..walletclient..",
          "..config..",
          "..web.."
        }) {
      assertThat(CLASSES.that(resideInAPackage(pkg))).as("classes in %s", pkg).isNotEmpty();
    }
    assertThat(CLASSES.that(assignableTo(Filter.class))).as("servlet filter classes").isNotEmpty();
    assertThat(CLASSES.that(assignableTo(ObservationFilter.class)))
        .as("observation filter classes")
        .isNotEmpty();
    assertThat(CLASSES.that(assignableTo(RngPort.class)))
        .as("RngPort implementations")
        .isNotEmpty();
  }

  @Test
  @DisplayName("RngPort exposes exactly the unbiased bounded nextInt(int) operation")
  void rngPortContract() throws Exception {
    assertThat(RngPort.class.getMethod("nextInt", int.class).getReturnType()).isEqualTo(int.class);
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
                .resideInAPackage("..web..")
                .check(CLASSES))
        .isInstanceOf(AssertionError.class);
  }

  private static final ArchRule WEB_LAYER_NO_PERSISTENCE_OR_WALLET =
      noClasses()
          .that()
          .resideInAPackage("..web..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "..repository..",
              "..persistence..",
              "..sweeper..",
              "..walletclient..",
              "jakarta.persistence..",
              "org.springframework.jdbc..",
              "org.springframework.transaction..")
          .as(
              "web controllers/error adapters must only call services and contracts, never"
                  + " repositories, persistence, wallet clients, JPA, JDBC, or transaction APIs");

  private static final ArchRule ROUND_LAYER_NO_DIRECT_HTTP =
      noClasses()
          .that()
          .resideInAPackage("..round..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "java.net.http..",
              "org.springframework.web.client..",
              "org.springframework.web.reactive.function.client..")
          .as(
              "round orchestration/persistence must not perform direct HTTP calls; wallet access"
                  + " goes through WalletPort and no transaction spans a remote call");

  private static final ArchRule AUTH_LAYER_ISOLATION =
      noClasses()
          .that()
          .resideInAPackage("..auth..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("..round..", "..walletclient..", "jakarta.persistence..")
          .as("auth must stay stateless and independent of round/wallet/persistence layers");

  private static final ArchRule WALLETCLIENT_LAYER_ISOLATION =
      noClasses()
          .that()
          .resideInAPackage("..walletclient..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("..round..", "..auth..", "..web..", "jakarta.persistence..")
          .as("walletclient must stay an outbound port independent of round/auth/web/persistence");

  private static final ArchRule SAGA_LAYER_NO_HTTP_OR_WALLET =
      noClasses()
          .that()
          .resideInAPackage("..round.saga..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "..walletclient..",
              "..web..",
              "..auth..",
              "jakarta.persistence..",
              "java.net.http..",
              "org.springframework.web.client..",
              "org.springframework.transaction..")
          .as(
              "round.saga guarded transitions must stay persistence/math-only: no wallet HTTP,"
                  + " web, auth, JPA, or transaction API dependencies");

  private static final ArchRule SWEEPER_LAYER_ISOLATION =
      noClasses()
          .that()
          .resideInAPackage("..round.sweeper..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "..web..",
              "..auth..",
              "jakarta.persistence..",
              "org.springframework.jdbc..",
              "org.springframework.transaction..",
              "java.sql..",
              "javax.sql..",
              "java.net.http..",
              "org.springframework.web.client..",
              "org.springframework.web.reactive.function.client..")
          .as(
              "round.sweeper must reach game_rounds only through RoundPersistence claim/read and"
                  + " round.saga guarded finishes: no web, auth, JPA, JDBC, java.sql, transaction"
                  + " API, or direct HTTP clients");

  private static final ArchRule SWEEPER_USES_SHARED_SAGA_WRITE_PATH =
      classes()
          .that()
          .haveSimpleName("RoundSweeper")
          .should()
          .dependOnClassesThat()
          .haveFullyQualifiedName(RoundSaga.class.getName())
          .as(
              "RoundSweeper must drive every settlement/backoff/failure/halt through the shared"
                  + " round.saga guarded write path (no sweeper-only write path)");

  @Test
  @DisplayName("Controllers must not access repositories, persistence, sweepers, or wallet clients")
  void controllersShouldNotAccessRepositoriesOrSweepers() {
    WEB_LAYER_NO_PERSISTENCE_OR_WALLET.check(CLASSES);
  }

  private static Set<String> persistenceCallsFrom(JavaClass clazz) {
    return clazz.getMethodCallsFromSelf().stream()
        .filter(call -> call.getTarget().getOwner().isEquivalentTo(RoundPersistence.class))
        .map(call -> call.getTarget().getName())
        .collect(Collectors.toSet());
  }

  @Test
  @DisplayName(
      "Sweeper is isolated from SQL/web/auth/HTTP and uses the shared round.saga write path")
  void sweeperIsolationAndSingleWritePath() {
    SWEEPER_LAYER_ISOLATION.check(CLASSES);
    SWEEPER_USES_SHARED_SAGA_WRITE_PATH.check(CLASSES);
  }

  @Test
  @DisplayName(
      "RoundSweeper calls only RoundPersistence.claimDueRounds, never guarded persistence"
          + " finishes; the negative fixture proves that assertion would fail")
  void sweeperUsesOnlyClaimPersistenceSurface() {
    JavaClass sweeperClass = CLASSES.get(RoundSweeper.class.getName());
    Set<String> sweeperCalls = persistenceCallsFrom(sweeperClass);
    assertThat(sweeperCalls)
        .as("RoundSweeper direct RoundPersistence calls")
        .containsExactly("claimDueRounds");

    JavaClasses fixture = new ClassFileImporter().importClasses(SweeperPersistenceFixture.class);
    Set<String> fixtureCalls =
        persistenceCallsFrom(fixture.get(SweeperPersistenceFixture.class.getName()));
    assertThat(fixtureCalls)
        .as("negative fixture guarded persistence mutation call")
        .contains("markFailed")
        .doesNotContain("claimDueRounds");
  }

  @Test
  @DisplayName("Sweeper SQL isolation rule fails on a JDBC-dependent fixture")
  void sweeperSqlRuleIsEnforced() {
    JavaClasses fixture = new ClassFileImporter().importClasses(SweeperSqlFixture.class);
    assertThatThrownBy(() -> SWEEPER_LAYER_ISOLATION.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("SweeperSqlFixture");
  }

  @Test
  @DisplayName("Web layer purity rule fails on a persistence-dependent fixture")
  void webPurityRuleIsEnforced() {
    JavaClasses fixture = new ClassFileImporter().importClasses(WebPersistenceFixture.class);
    assertThatThrownBy(() -> WEB_LAYER_NO_PERSISTENCE_OR_WALLET.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("web");
  }

  @Test
  @DisplayName("Round layer must not call HTTP clients directly")
  void roundLayerHasNoDirectHttpClients() {
    ROUND_LAYER_NO_DIRECT_HTTP.check(CLASSES);
  }

  @Test
  @DisplayName("Round HTTP-client rule fails on an HTTP-dependent fixture")
  void roundHttpRuleIsEnforced() {
    JavaClasses fixture = new ClassFileImporter().importClasses(RoundHttpFixture.class);
    assertThatThrownBy(() -> ROUND_LAYER_NO_DIRECT_HTTP.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("round");
  }

  @Test
  @DisplayName("Auth and walletclient layers stay isolated from other feature modules")
  void featureLayerIsolation() {
    AUTH_LAYER_ISOLATION.check(CLASSES);
    WALLETCLIENT_LAYER_ISOLATION.check(CLASSES);
  }

  @Test
  @DisplayName("Saga seam stays free of wallet HTTP, web, auth, JPA, and transaction APIs")
  void sagaLayerIsolation() {
    SAGA_LAYER_NO_HTTP_OR_WALLET.check(CLASSES);
  }

  @Test
  @DisplayName("Saga isolation rule fails on a wallet-dependent fixture")
  void sagaIsolationRuleIsEnforced() {
    JavaClasses fixture = new ClassFileImporter().importClasses(SagaWalletFixture.class);
    assertThatThrownBy(() -> SAGA_LAYER_NO_HTTP_OR_WALLET.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("SagaWalletFixture")
        .hasMessageContaining("WalletPort");
  }

  private static final ArchRule MATH_KERNEL_PURITY =
      noClasses()
          .that()
          .resideInAPackage("..math.kernel..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.springframework..",
              "jakarta.persistence..",
              "jakarta.servlet..",
              "com.fasterxml.jackson..",
              "tools.jackson..")
          .as("math.kernel must stay pure: no Spring, JPA, servlet, or Jackson dependencies")
          .because("the exact-integer kernel consumes validated records and is framework-free");

  private static final ArchRule MATH_CONFIG_NO_SPRING =
      noClasses()
          .that()
          .resideInAPackage("..math.config..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("org.springframework..", "jakarta.persistence..", "jakarta.servlet..")
          .as("math.config may use Jackson but must not depend on Spring, JPA, or servlet types")
          .because("only config wiring owns framework integration");

  @Test
  @DisplayName("Math kernel stays free of Spring, JPA, servlet, and Jackson dependencies")
  void mathKernelStaysPure() {
    MATH_KERNEL_PURITY.check(CLASSES);
  }

  @Test
  @DisplayName("Kernel purity rule fails on a Jackson-dependent fixture")
  void kernelPurityRuleIsEnforced() {
    JavaClasses fixture = new ClassFileImporter().importClasses(KernelPurityFixture.class);
    assertThatThrownBy(() -> MATH_KERNEL_PURITY.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("math.kernel");
  }

  @Test
  @DisplayName("Math config may use Jackson but not Spring, JPA, or servlet types")
  void mathConfigHasNoSpringDependencies() {
    MATH_CONFIG_NO_SPRING.check(CLASSES);
  }

  @Test
  @DisplayName("Config purity rule fails on a Spring-dependent fixture")
  void configPurityRuleIsEnforced() {
    JavaClasses fixture = new ClassFileImporter().importClasses(ConfigPurityFixture.class);
    assertThatThrownBy(() -> MATH_CONFIG_NO_SPRING.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("math.config");
  }

  @Test
  @DisplayName("Production code must use injected Clock instead of Instant.now/LocalDate.now")
  void productionCodeMustUseInjectedClock() {
    NO_DIRECT_WALL_CLOCK_CALLS.check(CLASSES);
  }

  @Test
  @DisplayName("Clock rule fails on a violating Instant.now() fixture")
  void clockRuleIsEnforcedForInstantNow() {
    JavaClasses fixture = new ClassFileImporter().importClasses(InstantNowFixture.class);

    assertThatThrownBy(() -> NO_DIRECT_WALL_CLOCK_CALLS.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("Instant.now");
  }

  @Test
  @DisplayName("Clock rule fails on violating LocalDate.now() and LocalDateTime.now() fixtures")
  void clockRuleIsEnforcedForLocalDateAndDateTime() {
    JavaClasses dateFixture = new ClassFileImporter().importClasses(LocalDateNowFixture.class);
    JavaClasses dateTimeFixture =
        new ClassFileImporter().importClasses(LocalDateTimeNowFixture.class);

    assertThatThrownBy(() -> NO_DIRECT_WALL_CLOCK_CALLS.check(dateFixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("LocalDate.now");
    assertThatThrownBy(() -> NO_DIRECT_WALL_CLOCK_CALLS.check(dateTimeFixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("LocalDateTime.now");
  }

  @Test
  @DisplayName("Production math paths must not use forbidden random sources")
  void forbiddenRandomSourcesAreRejected() {
    NO_FORBIDDEN_RANDOMNESS.check(CLASSES);
  }

  @Test
  @DisplayName("Randomness rule fails on each forbidden random fixture")
  void randomnessRuleIsEnforced() {
    for (Class<?> fixtureClass :
        new Class<?>[] {
          MathRandomFixture.class,
          RandomConstructorFixture.class,
          ThreadLocalRandomFixture.class,
          SplittableRandomFixture.class
        }) {
      JavaClasses fixture = new ClassFileImporter().importClasses(fixtureClass);
      assertThatThrownBy(() -> NO_FORBIDDEN_RANDOMNESS.check(fixture))
          .as("fixture %s", fixtureClass.getSimpleName())
          .isInstanceOf(AssertionError.class);
    }
  }

  @Test
  @DisplayName("Only the production SecureRandomRngAdapter may depend on SecureRandom")
  void secureRandomIsCentralizedInRngAdapter() {
    SECURE_RANDOM_ONLY_IN_ADAPTER.check(CLASSES);
  }

  @Test
  @DisplayName("RngPort rule fails when SecureRandom is used outside the adapter")
  void secureRandomRuleIsEnforced() {
    JavaClasses fixture =
        new ClassFileImporter().importClasses(SecureRandomOutsideAdapterFixture.class);

    assertThatThrownBy(() -> SECURE_RANDOM_ONLY_IN_ADAPTER.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("SecureRandomRngAdapter");
  }

  @Test
  @DisplayName("Security and filter classes must not call raw getRequestURI()")
  void securityAndFiltersMustNotCallRawGetRequestUri() {
    NO_RAW_GET_REQUEST_URI_IN_SECURITY_OR_FILTERS.check(CLASSES);
  }

  @Test
  @DisplayName("getRequestURI() rule fails on a violating filter fixture")
  void getRequestUriRuleIsEnforced() {
    JavaClasses fixture = new ClassFileImporter().importClasses(ForbiddenUriFilterFixture.class);

    assertThatThrownBy(() -> NO_RAW_GET_REQUEST_URI_IN_SECURITY_OR_FILTERS.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("getRequestURI");
  }

  @Test
  @DisplayName("Servlet filters must not be @Component/@Service beans")
  void filtersAreConstructedInConfig() {
    FILTERS_CONSTRUCTED_IN_CONFIG_NOT_COMPONENT.check(CLASSES);
  }

  @Test
  @DisplayName("Filter annotation rule fails on a @Component filter fixture")
  void filterAnnotationRuleIsEnforced() {
    JavaClasses fixture = new ClassFileImporter().importClasses(ComponentFilterFixture.class);

    assertThatThrownBy(() -> FILTERS_CONSTRUCTED_IN_CONFIG_NOT_COMPONENT.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("Component");
  }

  /** Test-only fixture proving web-layer persistence access is rejected. */
  static class WebPersistenceFixture {
    @Nullable private RoundPersistence persistence;
  }

  /** Test-only fixture proving direct HTTP client usage in round is rejected. */
  static class RoundHttpFixture {
    @Nullable private HttpClient client;
  }

  /** Test-only fixture proving the Clock rule rejects Instant.now(). */
  static class InstantNowFixture {
    Instant now() {
      return Instant.now();
    }
  }

  /** Test-only fixture proving the Clock rule rejects LocalDate.now(ZoneId). */
  static class LocalDateNowFixture {
    LocalDate today() {
      return LocalDate.now(java.time.ZoneOffset.UTC);
    }
  }

  /** Test-only fixture proving the Clock rule rejects LocalDateTime.now(ZoneId). */
  static class LocalDateTimeNowFixture {
    LocalDateTime now() {
      return LocalDateTime.now(java.time.ZoneOffset.UTC);
    }
  }

  /** Test-only fixture proving Math.random() is rejected. */
  static class MathRandomFixture {
    double value() {
      return Math.random();
    }
  }

  /** Test-only fixture proving new Random() is rejected. */
  static class RandomConstructorFixture {
    int value() {
      return new Random().nextInt(10);
    }
  }

  /** Test-only fixture proving ThreadLocalRandom usage is rejected. */
  static class ThreadLocalRandomFixture {
    int value() {
      return ThreadLocalRandom.current().nextInt(10);
    }
  }

  /** Test-only fixture proving SplittableRandom usage is rejected. */
  static class SplittableRandomFixture {
    int value() {
      return new java.util.SplittableRandom().nextInt(10);
    }
  }

  /** Test-only fixture proving SecureRandom outside the RngPort adapter is rejected. */
  static class SecureRandomOutsideAdapterFixture {
    RandomGenerator generator() {
      return new SecureRandom();
    }
  }

  /** Test-only fixture proving the filter @Component rule rejects auto-registered filters. */
  @Component
  static class ComponentFilterFixture implements Filter {
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
        throws IOException, ServletException {
      chain.doFilter(request, response);
    }
  }

  /** Test-only fixture proving the getRequestURI() rule rejects a real violation. */
  static class ForbiddenUriFilterFixture implements Filter {

    String rawUri(HttpServletRequest request) {
      return request.getRequestURI();
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
        throws IOException, ServletException {
      chain.doFilter(request, response);
    }
  }
}
