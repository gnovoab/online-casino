package com.gnovoab.casino.slot.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.SlotEngineApplication;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/** Loads the real yml files, fed only by the environment variables provisioning must set. */
class SlotUatStartupValidatorTest {

  private static final String DB_URL =
      "jdbc:postgresql://ep-cool-name-123456.eu-central-1.aws.neon.tech/slot_engine"
          + "?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory";

  private static Map<String, Object> provisioned() {
    Map<String, Object> vars = new HashMap<>();
    vars.put("SPRING_PROFILES_ACTIVE", "uat");
    vars.put("DB_URL", DB_URL);
    vars.put("DB_USER", "slot_engine_app");
    vars.put("DB_PASSWORD", "s3cret-value");
    vars.put("FLYWAY_DB_USER", "slot_engine_app");
    vars.put("FLYWAY_DB_PASSWORD", "s3cret-value");
    vars.put("SLOT_AUTH_ISSUER", "casino-uat");
    vars.put("SLOT_AUTH_AUDIENCE", "casino-uat-api");
    vars.put("SLOT_JWKS_URL", "https://casino-uat-backend.onrender.com/.well-known/jwks.json");
    vars.put("SLOT_WALLET_BASE_URL", "https://casino-uat-backend.onrender.com");
    return vars;
  }

  private static ConfigurableEnvironment environment(Map<String, Object> vars) {
    ConfigurableEnvironment env = new StandardEnvironment();
    env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
    env.getPropertySources()
        .replace(
            StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
            new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, vars));
    ConfigDataEnvironmentPostProcessor.applyTo(env);
    return env;
  }

  @Test
  void provisionedEnvironmentPassesWithWalletOff() {
    ConfigurableEnvironment env = environment(provisioned());

    assertThatCode(() -> SlotUatStartupValidator.validate(env)).doesNotThrowAnyException();
    assertThat(env.getProperty("slot.wallet.enabled")).isEqualTo("false");
    assertThat(env.getProperty("slot.sweeper.enabled")).isEqualTo("false");
  }

  @Test
  void walletCannotBeSwitchedOnEvenWithKeys() {
    Map<String, Object> vars = provisioned();
    vars.put("SLOT_WALLET_ENABLED", "true");
    assertRejected(vars, "slot.wallet.enabled");

    vars.put("SLOT_WALLET_SIGNING_PRIVATE_KEY_PEM", "private");
    vars.put("SLOT_WALLET_SIGNING_PUBLIC_KEY_PEM", "public");
    assertRejected(vars, "slot.sweeper.enabled");
  }

  @Test
  void unreadableDataSourcePropertiesAreRefusedByNameOnly() {
    Map<String, Object> vars = provisioned();
    vars.put("SPRING_DATASOURCE_HIKARI_DATASOURCEPROPERTIES", "s3cret-scalar");

    assertThatThrownBy(() -> SlotUatStartupValidator.validate(environment(vars)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("data-source-properties")
        .hasMessageNotContaining("s3cret");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "DB_URL",
        "DB_USER",
        "DB_PASSWORD",
        "FLYWAY_DB_USER",
        "FLYWAY_DB_PASSWORD",
        "SLOT_AUTH_ISSUER",
        "SLOT_AUTH_AUDIENCE",
        "SLOT_JWKS_URL",
        "SLOT_WALLET_BASE_URL"
      })
  void missingVariableIsRefused(String name) {
    Map<String, Object> vars = provisioned();
    vars.remove(name);
    assertRejected(vars, "uat profile rejected");
  }

  @ParameterizedTest
  @CsvSource({
    "SPRING_PROFILES_ACTIVE, 'uat,dev', dev or test",
    "SPRING_PROFILES_ACTIVE, 'uat,test', dev or test",
    "SLOT_AUTH_ISSUER, https://casino.gnovoab.com, slot.auth.issuer",
    "SLOT_AUTH_AUDIENCE, casino-api, slot.auth.audience",
    "SLOT_JWKS_URL, http://casino-uat-backend.onrender.com/.well-known/jwks.json, jwks-url",
    "SLOT_JWKS_URL, https://evil.example/.well-known/jwks.json, jwks-url",
    "SLOT_WALLET_BASE_URL, http://casino-uat-backend.onrender.com, slot.wallet.base-url",
    "SLOT_WALLET_JWTTTLSECONDS, 30, jwt-ttl-seconds",
    "SLOT_WALLET_SIGNINGKEYID, other-kid, signing-key-id",
    "SLOT_SWEEPER_ENABLED, true, slot.sweeper.enabled",
    "SLOT_WALLET_ENABLED, maybe, slot.wallet.enabled",
    "SLOT_WALLET_SIGNING_PRIVATE_KEY_PEM, private, signing-private-key-pem",
    "SLOT_WALLET_SIGNING_PUBLIC_KEY_PEM, public, signing-public-key-pem",
    "MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE_0, prometheus, exposure.include",
    "MANAGEMENT_ENDPOINT_HEALTH_SHOWCOMPONENTS, always, show-components",
    "MANAGEMENT_ENDPOINT_HEALTH_GROUP_X_SHOWDETAILS, always, health.group",
    "SPRING_JPA_HIBERNATE_DDLAUTO, update, ddl-auto",
    "SPRING_JPA_PROPERTIES_HIBERNATE_HBM2DDL_AUTO, update, hbm2ddl",
    "SPRING_FLYWAY_ENABLED, false, spring.flyway.enabled",
    "SPRING_MAIN_LAZYINITIALIZATION, true, lazy-initialization",
    "SPRING_DATASOURCE_TYPE, org.example.OtherDataSource, spring.datasource.type",
    "SPRING_DATASOURCE_JNDINAME, java:comp/env/db, jndi-name",
    "SPRING_DATASOURCE_HIKARI_DATASOURCECLASSNAME, org.example.Ds, data-source-class-name",
    "SPRING_DATASOURCE_HIKARI_DATASOURCEPROPERTIES_USER, other, data-source-properties",
    "SPRING_DATASOURCE_HIKARI_CONNECTIONINITSQL, SET role other, connection-init-sql",
    "SLOT_LOCK_TIMEOUT_MS, 0, connection-init-sql",
    "SLOT_LOCK_TIMEOUT_MS, -1, connection-init-sql",
    "DB_USER, neondb_owner, spring.datasource.username",
    "FLYWAY_DB_PASSWORD, different, one database role",
    "SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE, 20, maximum-pool-size",
    "SPRING_DATASOURCE_HIKARI_JDBCURL, jdbc:postgresql://x/y, jdbc-url must not be set",
    "MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE, 'health,prometheus', exposure.include",
    "SPRINGDOC_APIDOCS_ENABLED, true, api-docs.enabled",
    "SPRINGDOC_SWAGGERUI_ENABLED, true, swagger-ui.enabled"
  })
  void unsafeValueIsRefused(String name, String value, String message) {
    Map<String, Object> vars = provisioned();
    vars.put(name, value);
    assertRejected(vars, message);
  }

  @ParameterizedTest
  @CsvSource({
    "verify-full, require",
    "DefaultJavaSSLFactory, NonValidatingFactory",
    "&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory, ''",
    "/slot_engine, /neondb",
    "123456., 123456-pooler.",
    "aws.neon.tech, example.com",
    "ep-cool, user@ep-cool",
    "?sslmode, ?user=x&sslmode",
    "jdbc:postgresql, jdbc:h2"
  })
  void unsafeDatabaseUrlIsRefused(String from, String to) {
    Map<String, Object> vars = provisioned();
    vars.put("DB_URL", DB_URL.replace(from, to));
    assertRejected(vars, "spring.datasource.url");
  }

  @Test
  void refusalNeverPrintsValues() {
    Map<String, Object> vars = provisioned();
    vars.put("FLYWAY_DB_PASSWORD", "other-s3cret");
    vars.put("DB_URL", DB_URL.replace("verify-full", "disable"));

    assertThatThrownBy(() -> SlotUatStartupValidator.validate(environment(vars)))
        .hasMessageNotContaining("s3cret")
        .hasMessageNotContaining("ep-cool");
  }

  @Test
  void otherProfilesAreNotValidated() {
    assertThatCode(() -> SlotUatStartupValidator.validate(environment(new HashMap<>())))
        .doesNotThrowAnyException();
  }

  @Test
  void validatorIsRegisteredAndStopsStartupBeforeAnyBean() {
    SpringApplicationBuilder app =
        new SpringApplicationBuilder(SlotEngineApplication.class)
            .web(WebApplicationType.NONE)
            .profiles("uat");

    assertThatThrownBy(() -> app.run())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected");
  }

  private static void assertRejected(Map<String, Object> vars, String message) {
    ConfigurableEnvironment env = environment(vars);
    assertThatThrownBy(() -> SlotUatStartupValidator.validate(env))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(message);
  }
}
