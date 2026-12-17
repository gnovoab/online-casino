package com.gnovoab.casino;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.shared.security.AuthenticatedPlayer;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Controller;
import org.springframework.stereotype.Repository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RestController;

@DisplayName("Casino Architecture & Harness Fitness Functions")
class ArchitectureRulesTest {

  private static final JavaClasses CLASSES =
      new ClassFileImporter()
          .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
          .importPackages("com.gnovoab.casino");

  private static final ArchRule NO_RAW_GET_REQUEST_URI_IN_SECURITY_OR_FILTERS =
      noClasses()
          .that()
          .resideInAnyPackage("..security..", "..filter..")
          .or()
          .areAssignableTo(Filter.class)
          .should()
          .callMethod(HttpServletRequest.class, "getRequestURI")
          .as("security and servlet filter classes must not call raw request.getRequestURI()")
          .because(
              "SEC-1: raw getRequestURI() is undecoded and not context-path normalized, so"
                  + " percent-encoded or case-varied paths can bypass security guards; match the"
                  + " decoded application path with"
                  + " ServletRequestPathUtils.parseAndCache(request).pathWithinApplication() and a"
                  + " Spring PathPattern instead");

  /**
   * ArchUnit rule: Filters in {@code ..shared.security..} must not be annotated with
   * {@code @Component}, {@code @Service}, {@code @Repository}, {@code @Controller}, or
   * {@code @RestController}. They must be instantiated directly in {@code SecurityConfig} to ensure
   * proper filter chain ordering and dual-chain isolation (ADR-006).
   */
  private static final ArchRule NO_SPRING_STEREOTYPE_ON_SECURITY_FILTERS =
      com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes()
          .that()
          .resideInAPackage("..shared.security..")
          .and()
          .areAssignableTo(Filter.class)
          .should()
          .notBeAnnotatedWith(Component.class)
          .andShould()
          .notBeAnnotatedWith(Service.class)
          .andShould()
          .notBeAnnotatedWith(Repository.class)
          .andShould()
          .notBeAnnotatedWith(Controller.class)
          .andShould()
          .notBeAnnotatedWith(RestController.class)
          .as("filters in shared.security must not carry Spring stereotype annotations")
          .because(
              "ADR-006: Filters must be instantiated directly in SecurityConfig to control "
                  + "filter chain order and ensure dual-chain isolation. "
                  + "Auto-registration via @Component breaks ordering guarantees.");

  /**
   * ArchUnit rule: classes in {@code ..security..} must use the injected Clock instead of calling
   * Instant.now() / LocalDate.now() directly (deterministic time, ADR-006).
   */
  private static final ArchRule SECURITY_USES_INJECTED_CLOCK =
      noClasses()
          .that()
          .resideInAPackage("..security..")
          .should()
          .callMethod(LocalDate.class, "now")
          .orShould()
          .callMethod(Instant.class, "now")
          .as("security classes must use injected Clock instead of Instant.now/LocalDate.now")
          .because(
              "ADR-006 / test-plan determinism: time-dependent decisions use the injected Clock");

  /**
   * ArchUnit rule: internal controllers under {@code /v1/internal/**} must never reference the
   * player principal type {@link AuthenticatedPlayer} (TM-H3 structural isolation).
   */
  private static final ArchRule INTERNAL_CONTROLLERS_DO_NOT_USE_AUTHENTICATED_PLAYER =
      noClasses()
          .that()
          .resideInAPackage("..controller..")
          .and()
          .areAnnotatedWith(RestController.class)
          .and()
          .haveSimpleNameStartingWith("Internal")
          .should()
          .dependOnClassesThat()
          .areAssignableTo(AuthenticatedPlayer.class)
          .as("internal controllers must not depend on AuthenticatedPlayer")
          .because(
              "ADR-006 TM-H3: /v1/internal/** is isolated from player-chain principals and must "
                  + "authenticate only through AuthenticatedService");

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
          "..repository..",
          "..security.."
        }) {
      assertThat(CLASSES.that(resideInAPackage(pkg))).as("classes in %s", pkg).isNotEmpty();
    }
    assertThat(CLASSES.that(assignableTo(Filter.class))).as("servlet filter classes").isNotEmpty();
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

  @Test
  @DisplayName("SEC-1: Security and servlet filter classes must not call raw getRequestURI()")
  void securityAndFiltersMustCallRawGetRequestUri() {
    NO_RAW_GET_REQUEST_URI_IN_SECURITY_OR_FILTERS.check(CLASSES);
  }

  @Test
  @DisplayName("SEC-1: The getRequestURI() ArchUnit rule fails on a violating filter fixture")
  void getRequestUriRuleIsEnforced() {
    JavaClasses fixture = new ClassFileImporter().importClasses(ForbiddenUriFilterFixture.class);

    assertThatThrownBy(() -> NO_RAW_GET_REQUEST_URI_IN_SECURITY_OR_FILTERS.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("SEC-1")
        .hasMessageContaining("getRequestURI");
  }

  @Test
  @DisplayName(
      "SEC-2: Filters in shared.security must not carry @Component/@Service/@RestController")
  void securityFiltersMustNotHaveSpringStereotypes() {
    NO_SPRING_STEREOTYPE_ON_SECURITY_FILTERS.check(CLASSES);
  }

  @Test
  @DisplayName("SEC-2: The stereotype ban rule fails on a violating filter fixture")
  void securityFilterStereotypeRuleIsEnforced() {
    JavaClasses fixture =
        new ClassFileImporter()
            .importClasses(com.gnovoab.casino.shared.security.ComponentFilterFixture.class);

    assertThatThrownBy(() -> NO_SPRING_STEREOTYPE_ON_SECURITY_FILTERS.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("ComponentFilterFixture");
  }

  @Test
  @DisplayName("SEC-3: Classes in shared.security must use injected Clock")
  void securityClassesMustUseInjectedClock() {
    SECURITY_USES_INJECTED_CLOCK.check(CLASSES);
  }

  @Test
  @DisplayName("SEC-3: The security Clock rule fails on an Instant.now() fixture")
  void securityClockRuleIsEnforced() {
    JavaClasses fixture =
        new ClassFileImporter()
            .importClasses(com.gnovoab.casino.shared.security.SecurityClockFixture.class);

    assertThatThrownBy(() -> SECURITY_USES_INJECTED_CLOCK.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("SecurityClockFixture");
  }

  @Test
  @DisplayName("SEC-4: Internal controllers must not depend on AuthenticatedPlayer")
  void internalControllersMustNotDependOnAuthenticatedPlayer() {
    INTERNAL_CONTROLLERS_DO_NOT_USE_AUTHENTICATED_PLAYER.check(CLASSES);
  }

  @Test
  @DisplayName("SEC-4: The internal controller principal rule fails on a violating fixture")
  void internalControllerPrincipalRuleIsEnforced() {
    JavaClasses fixture =
        new ClassFileImporter()
            .importClasses(
                com.gnovoab.casino.wallet.controller.InternalControllerPlayerFixture.class);

    assertThatThrownBy(() -> INTERNAL_CONTROLLERS_DO_NOT_USE_AUTHENTICATED_PLAYER.check(fixture))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("InternalControllerPlayerFixture");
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
